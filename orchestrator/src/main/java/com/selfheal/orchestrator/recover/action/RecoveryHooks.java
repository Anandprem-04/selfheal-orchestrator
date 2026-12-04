package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.ReplicaView;

import java.time.Duration;
import java.time.Instant;

/**
 * What an action may ask of the orchestrator while it runs. Implemented by
 * recover/RecoveryExecutor; tests pass a fake.
 */
public interface RecoveryHooks {

    /**
     * Waits until the replica in {@code slot} passes its checks again, counting only
     * checks made after {@code since}.
     *
     * @return true when healthy within {@code limit}
     */
    boolean awaitHealthy(String slot, Instant since, Duration limit);

    /** Waits; tests replace this with an instant return. */
    void pause(Duration duration);

    /** Records a restart or replace for the crash-loop brake and the restarts table. */
    void restarted(ReplicaView replica, String action, FailureType cause);
}
