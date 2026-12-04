package com.selfheal.orchestrator.model;

import java.time.Instant;

/**
 * An unchangeable copy of a {@link Replica}, safe to read from any thread.
 * Made by {@link Replica#snapshot()} under the registry's lock.
 */
public record ReplicaView(
        String slot,
        String service,
        String containerId,
        int number,
        String ip,
        String imageId,
        String imageRef,
        Instant startedAt,
        boolean running,
        boolean paused,
        ReplicaState state,
        String reason,
        Instant stateSince,
        FailureType failureType,
        int okInRow,
        int failInRow,
        boolean passedSinceStart,
        HealthReading lastReading,
        Instant lastSeenOk,
        String version,
        Double cpuPercent,
        Double memoryMb,
        long memoryLimitBytes,
        long windowRequests,
        double windowErrorRatePct,
        String openIncidentId) {
}
