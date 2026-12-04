package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.recover.ActionJournal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Everything an action needs to run one repair.
 *
 * @param incidentId  groups every attempt for one failure
 * @param attempt     1 for the first try
 * @param failureType what went wrong
 * @param detectedAt  when the failure was noticed
 * @param routedOutAt when the replica was taken out of the gateway's list
 * @param replica     the replica, as it was when the decision was made
 * @param spec        the service's settings from its labels
 * @param platform    the way to Docker
 * @param journal     writes each step before it runs
 * @param hooks       waiting for health and recording restarts
 * @param settings    drain time, stop timeout, recovery time limit
 * @param clock       the time source
 */
public record ActionContext(
        String incidentId,
        int attempt,
        FailureType failureType,
        Instant detectedAt,
        Instant routedOutAt,
        ReplicaView replica,
        ServiceSpec spec,
        PlatformAdapter platform,
        ActionJournal journal,
        RecoveryHooks hooks,
        SelfHealProperties.Recovery settings,
        Clock clock) {

    /** A repair has the start-up grace plus a margin (30 s by default) to produce a healthy replica. */
    public Duration recoveryLimit() {
        return Duration.ofSeconds(spec.startupGraceSeconds() + (long) settings.getExtraSecondsAfterGrace());
    }

    /** The replica's process is still alive (a freeze or slowness rather than a crash), so requests may be in progress. */
    public boolean shouldDrain() {
        return replica.running() && (failureType == FailureType.NO_ANSWER || failureType == FailureType.DEGRADED);
    }
}
