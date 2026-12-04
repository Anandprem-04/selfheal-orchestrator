package com.selfheal.orchestrator.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.preflight.PreflightFinding;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Writes the orchestrator's records to PostgreSQL (the records-db container), using
 * plain JDBC. The tables are created by database/postgres/records/01_schema.sql.
 *
 * <p><b>Two kinds of writes.</b> Writes that return an id (decisions, journal steps,
 * deployments) run on the caller's thread, because the caller needs the id. All other
 * writes are queued and done by one background thread, so the engine thread never
 * waits for the database.
 *
 * <p><b>When the database is down.</b> Queued writes that fail are kept in memory (up to
 * {@value #MAX_PENDING}) and retried every 10 seconds. Id-returning writes return -1.
 * Queries return empty lists. Healing carries on in every case.
 *
 * <p>All SQL is in the {@link Sql} class, one constant per statement, so it is easy to
 * review; StoreSqlCheck in the tests runs every statement against a real PostgreSQL.
 */
public class PostgresRecordStore implements RecordStore, AutoCloseable {

    private static final Logger LOG = Logger.getLogger(PostgresRecordStore.class.getName());
    private static final int MAX_PENDING = 5000;
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };
    private static final TypeReference<List<Map<String, Object>>> LIST_OF_MAPS = new TypeReference<>() { };

    /** Every SQL statement used by this class. */
    public static final class Sql {
        private Sql() {
        }

        public static final String INSERT_DECISION =
                "INSERT INTO decisions (incident_id, attempt, service, replica_slot, container_id, failure_type, reason, "
                + "options, chosen_action, chosen_cost, outcome, outcome_note, detected_at, decided_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?) RETURNING id";
        public static final String FINISH_DECISION =
                "UPDATE decisions SET outcome = ?, outcome_note = ?, finished_at = ?, recovery_ms = ? WHERE id = ?";
        public static final String INSERT_JOURNAL =
                "INSERT INTO action_journal (incident_id, service, replica_slot, container_id, step, status, detail, started_at) "
                + "VALUES (?, ?, ?, ?, ?, 'STARTED', ?::jsonb, ?) RETURNING id";
        public static final String FINISH_JOURNAL =
                "UPDATE action_journal SET status = ?, detail = detail || ?::jsonb, finished_at = ? WHERE id = ?";
        public static final String OPEN_JOURNAL =
                "SELECT id, incident_id, service, replica_slot, container_id, step, status, detail, started_at, finished_at "
                + "FROM action_journal WHERE status = 'STARTED' ORDER BY started_at";
        public static final String ABANDON_JOURNAL =
                "UPDATE action_journal SET status = 'ABANDONED', finished_at = ?, "
                + "detail = detail || jsonb_build_object('note', ?::text) WHERE status = 'STARTED'";
        public static final String LOAD_ESTIMATES =
                "SELECT service, action, expected_seconds, success_chance, samples FROM estimates";
        public static final String UPSERT_ESTIMATE =
                "INSERT INTO estimates (service, action, expected_seconds, success_chance, samples, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (service, action) DO UPDATE SET "
                + "expected_seconds = EXCLUDED.expected_seconds, success_chance = EXCLUDED.success_chance, "
                + "samples = EXCLUDED.samples, updated_at = EXCLUDED.updated_at";
        public static final String INSERT_RESTART =
                "INSERT INTO restarts (service, replica_slot, container_id, action, cause, restarted_at) VALUES (?, ?, ?, ?, ?, ?)";
        public static final String INSERT_ALERT =
                "INSERT INTO alerts (level, kind, service, replica_slot, title, message, channel, status, attempts, created_at, sent_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)";
        public static final String UPSERT_MINUTE =
                "INSERT INTO minute_summary (replica_slot, minute, service, state, checks, failed_checks, avg_response_ms, "
                + "max_response_ms, requests, errors, cpu_pct, memory_mb) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (replica_slot, minute) DO UPDATE SET state = EXCLUDED.state, checks = EXCLUDED.checks, "
                + "failed_checks = EXCLUDED.failed_checks, avg_response_ms = EXCLUDED.avg_response_ms, "
                + "max_response_ms = EXCLUDED.max_response_ms, requests = EXCLUDED.requests, errors = EXCLUDED.errors, "
                + "cpu_pct = EXCLUDED.cpu_pct, memory_mb = EXCLUDED.memory_mb";
        public static final String UPSERT_PREFLIGHT =
                "INSERT INTO preflight_results (service, rule_id, level, message, first_seen, last_seen) VALUES (?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (service, rule_id) WHERE fixed_at IS NULL DO UPDATE SET level = EXCLUDED.level, "
                + "message = EXCLUDED.message, last_seen = EXCLUDED.last_seen";
        public static final String FIX_PREFLIGHT =
                "UPDATE preflight_results SET fixed_at = ? WHERE service = ? AND fixed_at IS NULL AND NOT (rule_id = ANY (?))";
        public static final String INSERT_DEPLOYMENT =
                "INSERT INTO deployments (service, old_image_id, new_image_id, old_version, new_version, outcome, started_at) "
                + "VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', ?) RETURNING id";
        public static final String FINISH_DEPLOYMENT =
                "UPDATE deployments SET outcome = ?, finished_at = ? WHERE id = ?";
        public static final String INSERT_AUDIT =
                "INSERT INTO audit (actor, action, target, detail, source_ip, at) VALUES (?, ?, ?, ?::jsonb, ?, ?)";
        public static final String INSERT_CAPTURED_LOGS =
                "INSERT INTO captured_logs (incident_id, service, replica_slot, lines, captured_at) VALUES (?, ?, ?, ?, ?)";
        public static final String RECENT_DECISIONS =
                "SELECT id, incident_id, attempt, service, replica_slot, container_id, failure_type, reason, options, "
                + "chosen_action, chosen_cost, outcome, outcome_note, detected_at, decided_at, finished_at, recovery_ms "
                + "FROM decisions WHERE (?::text IS NULL OR service = ?) ORDER BY decided_at DESC, id DESC LIMIT ?";
        public static final String RECENT_ALERTS =
                "SELECT id, level, kind, service, replica_slot, title, message, channel, status, created_at FROM alerts "
                + "WHERE channel = 'DASHBOARD' ORDER BY created_at DESC, id DESC LIMIT ?";
        public static final String OPEN_PREFLIGHT =
                "SELECT service, rule_id, level, message, first_seen, last_seen FROM preflight_results "
                + "WHERE fixed_at IS NULL ORDER BY service, level, rule_id";
        public static final String RECENT_DEPLOYMENTS =
                "SELECT id, service, old_image_id, new_image_id, old_version, new_version, outcome, started_at, finished_at "
                + "FROM deployments ORDER BY started_at DESC, id DESC LIMIT ?";
        public static final String RECENT_AUDIT =
                "SELECT id, actor, action, target, detail, source_ip, at FROM audit ORDER BY at DESC, id DESC LIMIT ?";
        public static final Map<String, String> PURGE = purgeStatements();

        private static Map<String, String> purgeStatements() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("decisions", "DELETE FROM decisions WHERE decided_at < ?");
            m.put("action_journal", "DELETE FROM action_journal WHERE started_at < ? AND status <> 'STARTED'");
            m.put("restarts", "DELETE FROM restarts WHERE restarted_at < ?");
            m.put("alerts", "DELETE FROM alerts WHERE created_at < ?");
            m.put("minute_summary", "DELETE FROM minute_summary WHERE minute < ?");
            m.put("deployments", "DELETE FROM deployments WHERE started_at < ?");
            m.put("audit", "DELETE FROM audit WHERE at < ?");
            m.put("captured_logs", "DELETE FROM captured_logs WHERE captured_at < ?");
            m.put("preflight_results", "DELETE FROM preflight_results WHERE fixed_at IS NOT NULL AND fixed_at < ?");
            return m;
        }
    }

    /** One unit of database work, repeated if it fails. */
    @FunctionalInterface
    private interface Work {
        void run(Connection connection) throws SQLException;
    }

    private final DataSource dataSource;
    private final ObjectMapper json;
    private final ScheduledExecutorService writer;
    private final Deque<Work> pending = new ArrayDeque<>();
    private volatile boolean available = true;
    private volatile long lastWarning;

    public PostgresRecordStore(DataSource dataSource, ObjectMapper json) {
        this.dataSource = dataSource;
        this.json = json;
        this.writer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "records-writer");
            t.setDaemon(true);
            return t;
        });
        writer.scheduleWithFixedDelay(this::retryPending, 10, 10, TimeUnit.SECONDS);
    }

    @Override
    public boolean available() {
        return available;
    }

    // ------------------------------------------------------------------ decisions

    @Override
    public long saveDecision(Records.Decision d) {
        return insertReturningId("save decision", Sql.INSERT_DECISION, ps -> {
            ps.setString(1, d.incidentId());
            ps.setInt(2, d.attempt());
            ps.setString(3, d.service());
            ps.setString(4, d.slot());
            ps.setString(5, d.containerId());
            ps.setString(6, d.failureType());
            ps.setString(7, d.reason());
            ps.setString(8, toJson(d.options()));
            ps.setString(9, d.chosenAction());
            setDouble(ps, 10, d.chosenCost());
            ps.setString(11, d.outcome());
            ps.setString(12, d.outcomeNote() == null ? "" : d.outcomeNote());
            ps.setObject(13, utc(d.detectedAt()));
            ps.setObject(14, utc(d.decidedAt()));
        });
    }

    @Override
    public void finishDecision(long id, String outcome, String note, Instant finishedAt, Long recoveryMs) {
        if (id < 0) {
            return;
        }
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.FINISH_DECISION)) {
                ps.setString(1, outcome);
                ps.setString(2, note == null ? "" : note);
                ps.setObject(3, utc(finishedAt));
                if (recoveryMs == null) {
                    ps.setNull(4, Types.BIGINT);
                } else {
                    ps.setLong(4, recoveryMs);
                }
                ps.setLong(5, id);
                ps.executeUpdate();
            }
        });
    }

    // ------------------------------------------------------------------ journal

    @Override
    public long journalStart(Records.JournalEntry e) {
        return insertReturningId("write journal step", Sql.INSERT_JOURNAL, ps -> {
            ps.setString(1, e.incidentId());
            ps.setString(2, e.service());
            ps.setString(3, e.slot());
            ps.setString(4, e.containerId());
            ps.setString(5, e.step());
            ps.setString(6, toJson(e.detail()));
            ps.setObject(7, utc(e.startedAt()));
        });
    }

    @Override
    public void journalFinish(long id, String status, Map<String, Object> detail, Instant at) {
        if (id < 0) {
            return;
        }
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.FINISH_JOURNAL)) {
                ps.setString(1, status);
                ps.setString(2, toJson(detail));
                ps.setObject(3, utc(at));
                ps.setLong(4, id);
                ps.executeUpdate();
            }
        });
    }

    @Override
    public List<Records.JournalEntry> openJournal() {
        List<Records.JournalEntry> result = new ArrayList<>();
        query("read open journal", Sql.OPEN_JOURNAL, ps -> { }, rs -> result.add(new Records.JournalEntry(
                rs.getLong("id"), rs.getString("incident_id"), rs.getString("service"), rs.getString("replica_slot"),
                rs.getString("container_id"), rs.getString("step"), rs.getString("status"),
                fromJsonMap(rs.getString("detail")), instant(rs, "started_at"), instant(rs, "finished_at"))));
        return result;
    }

    @Override
    public void abandonOpenJournal(String note, Instant at) {
        execute("close open journal", Sql.ABANDON_JOURNAL, ps -> {
            ps.setObject(1, utc(at));
            ps.setString(2, note);
        });
    }

    // ------------------------------------------------------------------ estimates and history

    @Override
    public List<EstimateStore.Row> loadEstimates() {
        List<EstimateStore.Row> result = new ArrayList<>();
        query("load estimates", Sql.LOAD_ESTIMATES, ps -> { }, rs -> result.add(new EstimateStore.Row(
                rs.getString("service"), rs.getString("action"), rs.getDouble("expected_seconds"),
                rs.getDouble("success_chance"), rs.getInt("samples"))));
        return result;
    }

    @Override
    public void saveEstimate(EstimateStore.Row row) {
        Instant now = Instant.now();
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.UPSERT_ESTIMATE)) {
                ps.setString(1, row.service());
                ps.setString(2, row.action());
                ps.setDouble(3, row.expectedSeconds());
                ps.setDouble(4, row.successChance());
                ps.setInt(5, row.samples());
                ps.setObject(6, utc(now));
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void recordRestart(String service, String slot, String containerId, String action, String cause, Instant at) {
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.INSERT_RESTART)) {
                ps.setString(1, service);
                ps.setString(2, slot);
                ps.setString(3, containerId);
                ps.setString(4, action);
                ps.setString(5, cause);
                ps.setObject(6, utc(at));
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void saveAlert(Alert alert, String channel, String status) {
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.INSERT_ALERT)) {
                ps.setString(1, alert.level().name());
                ps.setString(2, alert.kind());
                ps.setString(3, alert.service());
                ps.setString(4, alert.slot());
                ps.setString(5, truncate(alert.title(), 200));
                ps.setString(6, alert.message());
                ps.setString(7, channel);
                ps.setString(8, status);
                ps.setObject(9, utc(alert.at()));
                ps.setObject(10, "SENT".equals(status) ? utc(Instant.now()) : null);
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void saveMinuteSummaries(List<Records.MinuteSummary> rows) {
        if (rows.isEmpty()) {
            return;
        }
        List<Records.MinuteSummary> copy = List.copyOf(rows);
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.UPSERT_MINUTE)) {
                for (Records.MinuteSummary r : copy) {
                    ps.setString(1, r.slot());
                    ps.setObject(2, utc(r.minute()));
                    ps.setString(3, r.service());
                    ps.setString(4, r.state());
                    ps.setInt(5, r.checks());
                    ps.setInt(6, r.failedChecks());
                    setDouble(ps, 7, r.avgResponseMs());
                    if (r.maxResponseMs() == null) {
                        ps.setNull(8, Types.INTEGER);
                    } else {
                        ps.setInt(8, r.maxResponseMs());
                    }
                    ps.setInt(9, r.requests());
                    ps.setInt(10, r.errors());
                    setDouble(ps, 11, r.cpuPct());
                    setDouble(ps, 12, r.memoryMb());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        });
    }

    @Override
    public void savePreflight(String service, List<PreflightFinding> findings, Instant at) {
        List<PreflightFinding> copy = List.copyOf(findings);
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.UPSERT_PREFLIGHT)) {
                for (PreflightFinding f : copy) {
                    ps.setString(1, service);
                    ps.setString(2, f.ruleId());
                    ps.setString(3, f.level().name());
                    ps.setString(4, f.message());
                    ps.setObject(5, utc(at));
                    ps.setObject(6, utc(at));
                    ps.addBatch();
                }
                if (!copy.isEmpty()) {
                    ps.executeBatch();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(Sql.FIX_PREFLIGHT)) {
                Array ids = c.createArrayOf("text", copy.stream().map(PreflightFinding::ruleId).toArray());
                ps.setObject(1, utc(at));
                ps.setString(2, service);
                ps.setArray(3, ids);
                ps.executeUpdate();
            }
        });
    }

    @Override
    public long startDeployment(Records.Deployment d) {
        return insertReturningId("save deployment", Sql.INSERT_DEPLOYMENT, ps -> {
            ps.setString(1, d.service());
            ps.setString(2, d.oldImageId());
            ps.setString(3, d.newImageId());
            ps.setString(4, d.oldVersion());
            ps.setString(5, d.newVersion());
            ps.setObject(6, utc(d.startedAt()));
        });
    }

    @Override
    public void finishDeployment(long id, String outcome, Instant at) {
        if (id < 0) {
            return;
        }
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.FINISH_DEPLOYMENT)) {
                ps.setString(1, outcome);
                ps.setObject(2, utc(at));
                ps.setLong(3, id);
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void audit(String actor, String action, String target, Map<String, Object> detail, String sourceIp, Instant at) {
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.INSERT_AUDIT)) {
                ps.setString(1, truncate(actor, 80));
                ps.setString(2, action);
                ps.setString(3, truncate(target == null ? "" : target, 160));
                ps.setString(4, toJson(detail));
                ps.setString(5, sourceIp == null ? "" : truncate(sourceIp, 64));
                ps.setObject(6, utc(at));
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void saveCapturedLogs(String incidentId, String service, String slot, String lines, Instant at) {
        queue(c -> {
            try (PreparedStatement ps = c.prepareStatement(Sql.INSERT_CAPTURED_LOGS)) {
                ps.setString(1, incidentId);
                ps.setString(2, service);
                ps.setString(3, slot);
                ps.setString(4, lines);
                ps.setObject(5, utc(at));
                ps.executeUpdate();
            }
        });
    }

    // ------------------------------------------------------------------ queries

    @Override
    public List<Records.Decision> recentDecisions(String service, int limit) {
        List<Records.Decision> result = new ArrayList<>();
        query("read decisions", Sql.RECENT_DECISIONS, ps -> {
            ps.setString(1, service);
            ps.setString(2, service);
            ps.setInt(3, limit);
        }, rs -> {
            long recovery = rs.getLong("recovery_ms");
            Long recoveryMs = rs.wasNull() ? null : recovery;
            double cost = rs.getDouble("chosen_cost");
            Double chosenCost = rs.wasNull() ? null : cost;
            result.add(new Records.Decision(rs.getLong("id"), rs.getString("incident_id"), rs.getInt("attempt"),
                    rs.getString("service"), rs.getString("replica_slot"), rs.getString("container_id"),
                    rs.getString("failure_type"), rs.getString("reason"), fromJsonList(rs.getString("options")),
                    rs.getString("chosen_action"), chosenCost, rs.getString("outcome"), rs.getString("outcome_note"),
                    instant(rs, "detected_at"), instant(rs, "decided_at"), instant(rs, "finished_at"), recoveryMs));
        });
        return result;
    }

    @Override
    public List<Records.AlertRow> recentAlerts(int limit) {
        List<Records.AlertRow> result = new ArrayList<>();
        query("read alerts", Sql.RECENT_ALERTS, ps -> ps.setInt(1, limit), rs -> result.add(new Records.AlertRow(
                rs.getLong("id"), rs.getString("level"), rs.getString("kind"), rs.getString("service"),
                rs.getString("replica_slot"), rs.getString("title"), rs.getString("message"), rs.getString("channel"),
                rs.getString("status"), instant(rs, "created_at"))));
        return result;
    }

    @Override
    public List<Records.PreflightRow> openPreflight() {
        List<Records.PreflightRow> result = new ArrayList<>();
        query("read pre-flight findings", Sql.OPEN_PREFLIGHT, ps -> { }, rs -> result.add(new Records.PreflightRow(
                rs.getString("service"), rs.getString("rule_id"), rs.getString("level"), rs.getString("message"),
                instant(rs, "first_seen"), instant(rs, "last_seen"))));
        return result;
    }

    @Override
    public List<Records.Deployment> recentDeployments(int limit) {
        List<Records.Deployment> result = new ArrayList<>();
        query("read deployments", Sql.RECENT_DEPLOYMENTS, ps -> ps.setInt(1, limit), rs -> result.add(new Records.Deployment(
                rs.getLong("id"), rs.getString("service"), rs.getString("old_image_id"), rs.getString("new_image_id"),
                rs.getString("old_version"), rs.getString("new_version"), rs.getString("outcome"),
                instant(rs, "started_at"), instant(rs, "finished_at"))));
        return result;
    }

    @Override
    public List<Records.Audit> recentAudit(int limit) {
        List<Records.Audit> result = new ArrayList<>();
        query("read audit", Sql.RECENT_AUDIT, ps -> ps.setInt(1, limit), rs -> result.add(new Records.Audit(
                rs.getLong("id"), rs.getString("actor"), rs.getString("action"), rs.getString("target"),
                fromJsonMap(rs.getString("detail")), rs.getString("source_ip"), instant(rs, "at"))));
        return result;
    }

    // ------------------------------------------------------------------ housekeeping

    @Override
    public Map<String, Integer> purge(SelfHealProperties.Records r, Instant now) {
        Map<String, Integer> days = Map.of(
                "decisions", r.getDecisionsDays(), "action_journal", r.getJournalDays(),
                "restarts", r.getRestartsDays(), "alerts", r.getAlertsDays(),
                "minute_summary", r.getMinuteSummaryDays(), "deployments", r.getDeploymentsDays(),
                "audit", r.getAuditDays(), "captured_logs", r.getCapturedLogsDays(),
                "preflight_results", 30);
        Map<String, Integer> removed = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection()) {
            for (Map.Entry<String, String> statement : Sql.PURGE.entrySet()) {
                try (PreparedStatement ps = c.prepareStatement(statement.getValue())) {
                    ps.setObject(1, utc(now.minus(Duration.ofDays(days.get(statement.getKey())))));
                    removed.put(statement.getKey(), ps.executeUpdate());
                }
            }
            available = true;
        } catch (SQLException e) {
            fail("purge old records", e);
        }
        return removed;
    }

    @Override
    public void close() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ helpers

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    @FunctionalInterface
    private interface RowReader {
        void read(ResultSet rs) throws SQLException;
    }

    private long insertReturningId(String what, String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                available = true;
                return rs.next() ? rs.getLong(1) : -1;
            }
        } catch (SQLException e) {
            fail(what, e);
            return -1;
        }
    }

    private void execute(String what, String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            ps.executeUpdate();
            available = true;
        } catch (SQLException e) {
            fail(what, e);
        }
    }

    private void query(String what, String sql, Binder binder, RowReader reader) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    reader.read(rs);
                }
            }
            available = true;
        } catch (SQLException e) {
            fail(what, e);
        }
    }

    private void queue(Work work) {
        writer.execute(() -> runOrKeep(work));
    }

    private void runOrKeep(Work work) {
        try (Connection c = dataSource.getConnection()) {
            work.run(c);
            available = true;
        } catch (SQLException e) {
            fail("write record", e);
            synchronized (pending) {
                if (pending.size() >= MAX_PENDING) {
                    pending.pollFirst();
                }
                pending.addLast(work);
            }
        }
    }

    private void retryPending() {
        while (true) {
            Work next;
            synchronized (pending) {
                next = pending.pollFirst();
            }
            if (next == null) {
                return;
            }
            try (Connection c = dataSource.getConnection()) {
                next.run(c);
                available = true;
            } catch (SQLException e) {
                synchronized (pending) {
                    pending.addFirst(next);
                }
                fail("retry pending records", e);
                return;
            }
        }
    }

    private void fail(String what, SQLException e) {
        available = false;
        long now = System.currentTimeMillis();
        if (now - lastWarning > 60_000) {
            lastWarning = now;
            LOG.log(Level.WARNING, "Records database: could not " + what + " (" + e.getMessage()
                    + "). Healing continues; records are kept in memory and retried.");
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private Map<String, Object> fromJsonMap(String text) {
        try {
            return text == null ? Map.of() : json.readValue(text, MAP);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<Map<String, Object>> fromJsonList(String text) {
        try {
            return text == null ? List.of() : json.readValue(text, LIST_OF_MAPS);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static void setDouble(PreparedStatement ps, int index, Double value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.DOUBLE);
        } else {
            ps.setDouble(index, value);
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
