package com.selfheal.orchestrator.api.dto;

import java.time.Instant;
import java.util.List;

/** One service in the status API, with all its replicas. */
public record ServiceStatus(
        String service,
        String state,
        int replicasDeclared,
        int replicasHealthy,
        Instant checkedAt,
        String route,
        int weight,
        String check,
        boolean stateful,
        boolean observeOnly,
        List<String> problems,
        boolean deploying,
        String version,
        String previousVersion,
        List<ReplicaStatus> replicas) {
}
