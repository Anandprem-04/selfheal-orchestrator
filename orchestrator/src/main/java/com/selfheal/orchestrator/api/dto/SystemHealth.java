package com.selfheal.orchestrator.api.dto;

import java.time.Instant;
import java.util.Map;

/** The answer of {@code GET /api/v1/health}: one summary for the whole system. */
public record SystemHealth(
        String status,
        Instant checkedAt,
        Instant orchestratorStartedAt,
        boolean warmingUp,
        boolean dockerReachable,
        boolean gatewayInSync,
        boolean recordsAvailable,
        Brake sharedFailureBrake,
        int services,
        int replicas,
        int replicasHealthy,
        Map<String, Integer> servicesByState) {

    /** The shared-failure brake. */
    public record Brake(boolean engaged, Instant since, String reason) {
    }
}
