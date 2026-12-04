package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.monitor.MetricsWindow;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Works out each replica's state from its readings (architecture Part 6.2). Runs every
 * second for every replica, on the engine thread.
 *
 * <p>Failures that Docker reports (crash, out of memory, stop by a person) are handled
 * by core/Engine when the event arrives; this class handles everything that is seen
 * through checks and gateway figures. The rules, in order:
 * <ol>
 *   <li>Replicas being repaired, stopped on purpose or finished are left alone.</li>
 *   <li>A failed or needs-attention replica that passes two checks again is healthy.</li>
 *   <li>Workers ({@code process} check) are healthy while running.</li>
 *   <li>Within the start-up grace, failures are ignored; two good checks make it healthy
 *       at once. The grace is a maximum, not a fixed wait.</li>
 *   <li>After the grace, a replica that never passed a check needs attention (EC-14):
 *       restarting it would only repeat the problem.</li>
 *   <li>Three failed checks in a row: failed.</li>
 *   <li>Too many errors or too slow over the last 10 seconds: degraded.</li>
 *   <li>Two good checks in a row: healthy.</li>
 * </ol>
 * This class is pure: it reads a replica and returns a verdict, and changes nothing.
 */
public final class FailureDetector {

    /** A new state for a replica. */
    public record Verdict(ReplicaState state, String reason, FailureType failureType) {
    }

    private final SelfHealProperties.Checks checks;
    private final SelfHealProperties.Detector detector;

    public FailureDetector(SelfHealProperties.Checks checks, SelfHealProperties.Detector detector) {
        this.checks = checks;
        this.detector = detector;
    }

    /**
     * @param deploying true while the service is rolling out a new image
     * @return the new state, or null when the state stays as it is
     */
    public Verdict evaluate(Replica r, ServiceSpec spec, MetricsWindow.Totals window, Instant now, boolean deploying) {
        ReplicaState state = r.state();
        if (state == ReplicaState.RECOVERING || state == ReplicaState.STOPPED_BY_OPERATOR || state == ReplicaState.FINISHED) {
            return null;
        }
        if (state == ReplicaState.FAILED || state == ReplicaState.NEEDS_ATTENTION) {
            if (r.running() && r.okInRow() >= checks.getHealthyAfter()) {
                return new Verdict(ReplicaState.HEALTHY, "answering again (" + r.okInRow() + " good checks in a row)", null);
            }
            return null;
        }
        if (spec.check() == CheckType.PROCESS) {
            if (r.running() && state != ReplicaState.HEALTHY) {
                return new Verdict(ReplicaState.HEALTHY, "running", null);
            }
            return null;
        }

        Instant graceFrom = r.graceFrom() != null ? r.graceFrom() : r.stateSince();
        boolean inGrace = !r.passedSinceStart()
                && now.isBefore(graceFrom.plus(Duration.ofSeconds(spec.startupGraceSeconds())));
        if (inGrace) {
            return null;
        }
        if (!r.passedSinceStart()) {
            String last = lastError(r);
            String why = deploying
                    ? "the new version never passed a health check within its start-up grace of "
                    + spec.startupGraceSeconds() + " s" + last
                    : "never passed a health check within its start-up grace of " + spec.startupGraceSeconds()
                    + " s; probably misconfigured (health port or path?)" + last;
            return new Verdict(ReplicaState.NEEDS_ATTENTION, why, FailureType.NEVER_HEALTHY);
        }
        if (r.failInRow() >= checks.getFailedAfter()) {
            return new Verdict(ReplicaState.FAILED, describeFailure(r), FailureType.NO_ANSWER);
        }
        String degradedReason = degradedReason(r, spec, window);
        if (degradedReason != null) {
            return state == ReplicaState.DEGRADED ? null : new Verdict(ReplicaState.DEGRADED, degradedReason, FailureType.DEGRADED);
        }
        if (r.okInRow() >= checks.getHealthyAfter() && state != ReplicaState.HEALTHY) {
            return new Verdict(ReplicaState.HEALTHY, "passing checks", null);
        }
        return null;
    }

    private String degradedReason(Replica r, ServiceSpec spec, MetricsWindow.Totals w) {
        if (w.requests() >= detector.getDegradedMinRequests()) {
            if (w.errorRate() > detector.getDegradedErrorRate()) {
                return String.format(Locale.ROOT, "%.0f%% of %d requests failed in the last %d s",
                        w.errorRate() * 100, w.requests(), detector.getDegradedWindowSeconds());
            }
            if (w.avgMs() > spec.latencyLimitMs()) {
                return String.format(Locale.ROOT, "average response %.0f ms over the last %d s, above the limit of %d ms",
                        w.avgMs(), detector.getDegradedWindowSeconds(), spec.latencyLimitMs());
            }
        }
        if (r.slowInRow() >= detector.getSlowChecksInRow()) {
            return "health answers slower than " + spec.latencyLimitMs() + " ms, " + r.slowInRow() + " times in a row";
        }
        return null;
    }

    private static String describeFailure(Replica r) {
        HealthReading last = r.lastReading();
        String error = last == null || last.error() == null ? "no good answer" : last.error();
        return error + " (" + r.failInRow() + " checks in a row)";
    }

    private static String lastError(Replica r) {
        HealthReading last = r.lastReading();
        return last == null || last.error() == null ? "" : "; last check: " + last.error();
    }
}
