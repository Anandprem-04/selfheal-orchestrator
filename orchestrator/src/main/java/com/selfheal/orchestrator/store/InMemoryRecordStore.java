package com.selfheal.orchestrator.store;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.preflight.PreflightFinding;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps records in memory only. Used by the tests, and in production when
 * {@code selfheal.records.enabled} is false. Everything is lost on restart, and each
 * list keeps only its newest 2000 rows.
 */
public class InMemoryRecordStore implements RecordStore {

    private static final int CAP = 2000;

    private final AtomicLong ids = new AtomicLong();
    private final List<Records.Decision> decisions = new ArrayList<>();
    private final Map<Long, Records.JournalEntry> journal = new LinkedHashMap<>();
    private final Map<String, EstimateStore.Row> estimates = new HashMap<>();
    private final List<String> restarts = new ArrayList<>();
    private final List<Records.AlertRow> alerts = new ArrayList<>();
    private final List<Records.MinuteSummary> minutes = new ArrayList<>();
    private final Map<String, Records.PreflightRow> preflight = new LinkedHashMap<>();
    private final List<Records.Deployment> deployments = new ArrayList<>();
    private final List<Records.Audit> audit = new ArrayList<>();
    private final List<String> capturedLogs = new ArrayList<>();

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public synchronized long saveDecision(Records.Decision d) {
        long id = ids.incrementAndGet();
        add(decisions, new Records.Decision(id, d.incidentId(), d.attempt(), d.service(), d.slot(), d.containerId(),
                d.failureType(), d.reason(), d.options(), d.chosenAction(), d.chosenCost(), d.outcome(),
                d.outcomeNote(), d.detectedAt(), d.decidedAt(), d.finishedAt(), d.recoveryMs()));
        return id;
    }

    @Override
    public synchronized void finishDecision(long id, String outcome, String note, Instant finishedAt, Long recoveryMs) {
        for (int i = 0; i < decisions.size(); i++) {
            Records.Decision d = decisions.get(i);
            if (d.id() == id) {
                decisions.set(i, new Records.Decision(id, d.incidentId(), d.attempt(), d.service(), d.slot(),
                        d.containerId(), d.failureType(), d.reason(), d.options(), d.chosenAction(), d.chosenCost(),
                        outcome, note, d.detectedAt(), d.decidedAt(), finishedAt, recoveryMs));
            }
        }
    }

    @Override
    public synchronized long journalStart(Records.JournalEntry e) {
        long id = ids.incrementAndGet();
        journal.put(id, new Records.JournalEntry(id, e.incidentId(), e.service(), e.slot(), e.containerId(), e.step(),
                "STARTED", e.detail(), e.startedAt(), null));
        return id;
    }

    @Override
    public synchronized void journalFinish(long id, String status, Map<String, Object> detail, Instant at) {
        Records.JournalEntry e = journal.get(id);
        if (e != null) {
            Map<String, Object> merged = new HashMap<>(e.detail());
            merged.putAll(detail);
            journal.put(id, new Records.JournalEntry(id, e.incidentId(), e.service(), e.slot(), e.containerId(),
                    e.step(), status, merged, e.startedAt(), at));
        }
    }

    @Override
    public synchronized List<Records.JournalEntry> openJournal() {
        List<Records.JournalEntry> open = new ArrayList<>();
        for (Records.JournalEntry e : journal.values()) {
            if ("STARTED".equals(e.status())) {
                open.add(e);
            }
        }
        return open;
    }

    @Override
    public synchronized void abandonOpenJournal(String note, Instant at) {
        for (Records.JournalEntry e : openJournal()) {
            journalFinish(e.id(), "ABANDONED", Map.of("note", note), at);
        }
    }

    @Override
    public synchronized List<EstimateStore.Row> loadEstimates() {
        return new ArrayList<>(estimates.values());
    }

    @Override
    public synchronized void saveEstimate(EstimateStore.Row row) {
        estimates.put(row.service() + "/" + row.action(), row);
    }

    @Override
    public synchronized void recordRestart(String service, String slot, String containerId, String action, String cause, Instant at) {
        add(restarts, at + " " + slot + " " + action + " " + cause);
    }

    @Override
    public synchronized void saveAlert(Alert alert, String channel, String status) {
        add(alerts, new Records.AlertRow(ids.incrementAndGet(), alert.level().name(), alert.kind(), alert.service(),
                alert.slot(), alert.title(), alert.message(), channel, status, alert.at()));
    }

    @Override
    public synchronized void saveMinuteSummaries(List<Records.MinuteSummary> rows) {
        rows.forEach(r -> add(minutes, r));
    }

    @Override
    public synchronized void savePreflight(String service, List<PreflightFinding> findings, Instant at) {
        preflight.keySet().removeIf(k -> k.startsWith(service + "/"));
        for (PreflightFinding f : findings) {
            preflight.put(service + "/" + f.ruleId(),
                    new Records.PreflightRow(service, f.ruleId(), f.level().name(), f.message(), at, at));
        }
    }

    @Override
    public synchronized long startDeployment(Records.Deployment d) {
        long id = ids.incrementAndGet();
        add(deployments, new Records.Deployment(id, d.service(), d.oldImageId(), d.newImageId(), d.oldVersion(),
                d.newVersion(), "IN_PROGRESS", d.startedAt(), null));
        return id;
    }

    @Override
    public synchronized void finishDeployment(long id, String outcome, Instant at) {
        for (int i = 0; i < deployments.size(); i++) {
            Records.Deployment d = deployments.get(i);
            if (d.id() == id) {
                deployments.set(i, new Records.Deployment(id, d.service(), d.oldImageId(), d.newImageId(),
                        d.oldVersion(), d.newVersion(), outcome, d.startedAt(), at));
            }
        }
    }

    @Override
    public synchronized void audit(String actor, String action, String target, Map<String, Object> detail, String sourceIp, Instant at) {
        add(audit, new Records.Audit(ids.incrementAndGet(), actor, action, target, detail, sourceIp, at));
    }

    @Override
    public synchronized void saveCapturedLogs(String incidentId, String service, String slot, String lines, Instant at) {
        add(capturedLogs, incidentId + " " + slot + "\n" + lines);
    }

    @Override
    public synchronized List<Records.Decision> recentDecisions(String service, int limit) {
        List<Records.Decision> result = new ArrayList<>();
        for (int i = decisions.size() - 1; i >= 0 && result.size() < limit; i--) {
            Records.Decision d = decisions.get(i);
            if (service == null || service.equals(d.service())) {
                result.add(d);
            }
        }
        return result;
    }

    @Override
    public synchronized List<Records.AlertRow> recentAlerts(int limit) {
        return newestFirst(alerts, limit);
    }

    @Override
    public synchronized List<Records.PreflightRow> openPreflight() {
        return new ArrayList<>(preflight.values());
    }

    @Override
    public synchronized List<Records.Deployment> recentDeployments(int limit) {
        return newestFirst(deployments, limit);
    }

    @Override
    public synchronized List<Records.Audit> recentAudit(int limit) {
        return newestFirst(audit, limit);
    }

    @Override
    public Map<String, Integer> purge(SelfHealProperties.Records retention, Instant now) {
        return Map.of();
    }

    /** For tests: every restart recorded, as text lines. */
    public synchronized List<String> restarts() {
        return new ArrayList<>(restarts);
    }

    private static <T> void add(List<T> list, T item) {
        list.add(item);
        if (list.size() > CAP) {
            list.remove(0);
        }
    }

    private static <T> List<T> newestFirst(List<T> list, int limit) {
        List<T> copy = new ArrayList<>(list);
        Collections.reverse(copy);
        return copy.subList(0, Math.min(limit, copy.size()));
    }
}
