package com.selfheal.orchestrator.store;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The row shapes read from and written to the records database. Each matches one table
 * in database/postgres/records/01_schema.sql.
 */
public final class Records {

    private Records() {
    }

    /** decisions table. */
    public record Decision(long id, String incidentId, int attempt, String service, String slot, String containerId,
                           String failureType, String reason, List<Map<String, Object>> options, String chosenAction,
                           Double chosenCost, String outcome, String outcomeNote, Instant detectedAt,
                           Instant decidedAt, Instant finishedAt, Long recoveryMs) {
    }

    /** action_journal table. */
    public record JournalEntry(long id, String incidentId, String service, String slot, String containerId,
                               String step, String status, Map<String, Object> detail, Instant startedAt,
                               Instant finishedAt) {
    }

    /** alerts table. */
    public record AlertRow(long id, String level, String kind, String service, String slot, String title,
                           String message, String channel, String status, Instant createdAt) {
    }

    /** minute_summary table. */
    public record MinuteSummary(String slot, Instant minute, String service, String state, int checks,
                                int failedChecks, Double avgResponseMs, Integer maxResponseMs, int requests,
                                int errors, Double cpuPct, Double memoryMb) {
    }

    /** preflight_results table (open findings only). */
    public record PreflightRow(String service, String ruleId, String level, String message, Instant firstSeen,
                               Instant lastSeen) {
    }

    /** deployments table. */
    public record Deployment(long id, String service, String oldImageId, String newImageId, String oldVersion,
                             String newVersion, String outcome, Instant startedAt, Instant finishedAt) {
    }

    /** audit table. */
    public record Audit(long id, String actor, String action, String target, Map<String, Object> detail,
                        String sourceIp, Instant at) {
    }
}
