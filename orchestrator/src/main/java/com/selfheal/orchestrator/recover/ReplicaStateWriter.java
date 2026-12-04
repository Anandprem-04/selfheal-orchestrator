package com.selfheal.orchestrator.recover;

import com.selfheal.orchestrator.model.FailureType;

/**
 * How a repair running on its own thread changes a replica's state. Implemented by
 * core/Engine, which applies each change on the engine thread, so only one thread ever
 * changes replicas.
 */
public interface ReplicaStateWriter {

    void markRecovering(String slot, String incidentId, String action);

    void markRecovered(String slot, String note);

    void markNeedsAttention(String slot, String reason, FailureType type);

    /** Ends the incident without changing the state, for example when a brake stopped it. */
    void closeIncident(String slot);
}
