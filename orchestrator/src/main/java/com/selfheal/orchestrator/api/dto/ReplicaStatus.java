package com.selfheal.orchestrator.api.dto;

import java.time.Instant;
import java.util.Map;

/**
 * One replica in the status API. Field names appear in snake_case in JSON.
 *
 * <p>A replica that did not answer its last check has {@code reachable: false},
 * {@code data: {}} and a {@code reason}. That is never an error: the response is still
 * HTTP 200 (architecture Part 2.3).
 */
public record ReplicaStatus(
        String id,
        String containerId,
        String state,
        boolean reachable,
        String reason,
        Instant stateSince,
        Instant lastSeen,
        Instant checkedAt,
        Long responseMs,
        Double cpuPct,
        Double memoryMb,
        double errorRatePct,
        long requests10s,
        String version,
        Instant startedAt,
        String image,
        String incident,
        Map<String, Object> data) {
}
