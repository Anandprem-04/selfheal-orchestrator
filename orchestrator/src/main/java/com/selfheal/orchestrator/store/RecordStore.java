package com.selfheal.orchestrator.store;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.preflight.PreflightFinding;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Everything the orchestrator writes down, and the queries the API needs.
 *
 * <p>Today's implementation is {@link PostgresRecordStore}; {@link InMemoryRecordStore}
 * is used by tests and when records are switched off. A future store only has to
 * implement this interface (architecture Part 12.1).
 *
 * <p><b>Records never stop healing.</b> When the database cannot be reached, methods
 * that return an id return -1, writes are kept in memory and retried, and queries
 * return empty lists. Repairs carry on either way.
 */
public interface RecordStore {

    /** True when the last database operation worked. */
    boolean available();

    // ------------------------------------------------------------------ decisions

    /** Saves a decision and returns its id, or -1 when the database is not reachable. */
    long saveDecision(Records.Decision decision);

    void finishDecision(long id, String outcome, String note, Instant finishedAt, Long recoveryMs);

    // ------------------------------------------------------------------ journal

    /** Writes a repair step before it runs. Returns its id, or -1. */
    long journalStart(Records.JournalEntry entry);

    void journalFinish(long id, String status, Map<String, Object> detail, Instant at);

    /** Steps that were started and never finished, oldest first. */
    List<Records.JournalEntry> openJournal();

    /** Marks every unfinished step as abandoned, after the reconciler has dealt with them. */
    void abandonOpenJournal(String note, Instant at);

    // ------------------------------------------------------------------ estimates and history

    List<EstimateStore.Row> loadEstimates();

    void saveEstimate(EstimateStore.Row row);

    void recordRestart(String service, String slot, String containerId, String action, String cause, Instant at);

    void saveAlert(Alert alert, String channel, String status);

    void saveMinuteSummaries(List<Records.MinuteSummary> rows);

    /** Saves the current findings of one service; earlier findings no longer present are marked fixed. */
    void savePreflight(String service, List<PreflightFinding> findings, Instant at);

    long startDeployment(Records.Deployment deployment);

    void finishDeployment(long id, String outcome, Instant at);

    void audit(String actor, String action, String target, Map<String, Object> detail, String sourceIp, Instant at);

    void saveCapturedLogs(String incidentId, String service, String slot, String lines, Instant at);

    // ------------------------------------------------------------------ queries for the API

    List<Records.Decision> recentDecisions(String service, int limit);

    List<Records.AlertRow> recentAlerts(int limit);

    List<Records.PreflightRow> openPreflight();

    List<Records.Deployment> recentDeployments(int limit);

    List<Records.Audit> recentAudit(int limit);

    // ------------------------------------------------------------------ housekeeping

    /** Deletes rows older than their retention period. Returns the number removed per table. */
    Map<String, Integer> purge(SelfHealProperties.Records retention, Instant now);
}
