package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.monitor.MetricsWindow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The detection rules of architecture Part 6.2. */
class FailureDetectorTest {

    private static final Instant T0 = Instant.parse("2026-12-03T20:00:00Z");
    private static final MetricsWindow.Totals QUIET = new MetricsWindow.Totals(0, 0, 0, 0);

    private final SelfHealProperties settings = new SelfHealProperties();
    private final FailureDetector detector = new FailureDetector(settings.getChecks(), settings.getDetector());
    private final ServiceSpec spec = new ServiceSpec("payment", 5, CheckType.HTTP, "/health", 8080, "/api/payments",
            40, 1000, false, false, null);

    private Replica started() {
        Replica r = new Replica("selfheal-payment-1", "payment", T0);
        r.resetForNewStart(T0);
        return r;
    }

    private static HealthReading ok(Instant at, long ms) {
        return HealthReading.passed(at, 200, ms, Map.of("status", "UP"), "1.0.0");
    }

    private static HealthReading timeout(Instant at) {
        return HealthReading.failed(at, false, 0, 1000, "no answer within 1000 ms");
    }

    @Test
    void failuresDuringGraceAreIgnored() {
        Replica r = started();
        for (int i = 0; i < 5; i++) {
            r.recordReading(timeout(T0.plusSeconds(2L * i)), 1000);
        }
        assertNull(detector.evaluate(r, spec, QUIET, T0.plusSeconds(10), false));
    }

    @Test
    void twoGoodChecksDuringGraceMakeItHealthyAtOnce() {
        Replica r = started();
        r.recordReading(ok(T0.plusSeconds(8), 12), 1000);
        r.recordReading(ok(T0.plusSeconds(10), 12), 1000);
        FailureDetector.Verdict v = detector.evaluate(r, spec, QUIET, T0.plusSeconds(10), false);
        assertEquals(ReplicaState.HEALTHY, v.state(), "the grace is a maximum, not a fixed wait");
    }

    @Test
    void neverHealthyAfterGraceNeedsAttention() {
        Replica r = started();
        r.recordReading(HealthReading.failed(T0.plusSeconds(39), false, 0, 3, "connection refused on port 8080"), 1000);
        FailureDetector.Verdict v = detector.evaluate(r, spec, QUIET, T0.plusSeconds(41), false);
        assertEquals(ReplicaState.NEEDS_ATTENTION, v.state());
        assertEquals(FailureType.NEVER_HEALTHY, v.failureType());
        assertTrue(v.reason().contains("connection refused"));
    }

    @Test
    void threeFailedChecksMeanFailed() {
        Replica r = started();
        r.recordReading(ok(T0.plusSeconds(10), 10), 1000);
        r.recordReading(ok(T0.plusSeconds(12), 10), 1000);
        r.moveTo(ReplicaState.HEALTHY, "ok", T0.plusSeconds(12));
        r.recordReading(timeout(T0.plusSeconds(60)), 1000);
        r.recordReading(timeout(T0.plusSeconds(62)), 1000);
        assertNull(detector.evaluate(r, spec, QUIET, T0.plusSeconds(62), false), "two failures are not enough");
        r.recordReading(timeout(T0.plusSeconds(64)), 1000);
        FailureDetector.Verdict v = detector.evaluate(r, spec, QUIET, T0.plusSeconds(64), false);
        assertEquals(ReplicaState.FAILED, v.state());
        assertEquals(FailureType.NO_ANSWER, v.failureType());
    }

    @Test
    void manyFailedRequestsMeanDegraded() {
        Replica r = healthy();
        FailureDetector.Verdict v = detector.evaluate(r, spec, new MetricsWindow.Totals(20, 6, 40, 90),
                T0.plusSeconds(100), false);
        assertEquals(ReplicaState.DEGRADED, v.state());
        assertTrue(v.reason().contains("30%"));
    }

    @Test
    void tooFewRequestsAreNotJudged() {
        Replica r = healthy();
        assertNull(detector.evaluate(r, spec, new MetricsWindow.Totals(3, 3, 40, 90), T0.plusSeconds(100), false));
    }

    @Test
    void slowAnswersMeanDegraded() {
        Replica r = healthy();
        FailureDetector.Verdict v = detector.evaluate(r, spec, new MetricsWindow.Totals(50, 0, 1500, 3000),
                T0.plusSeconds(100), false);
        assertEquals(ReplicaState.DEGRADED, v.state());
    }

    @Test
    void failedReplicaThatAnswersAgainIsHealthy() {
        Replica r = healthy();
        r.moveTo(ReplicaState.FAILED, "x", T0.plusSeconds(90));
        r.recordReading(ok(T0.plusSeconds(92), 10), 1000);
        r.recordReading(ok(T0.plusSeconds(94), 10), 1000);
        assertEquals(ReplicaState.HEALTHY, detector.evaluate(r, spec, QUIET, T0.plusSeconds(94), false).state());
    }

    @Test
    void replicasBeingRepairedOrStoppedAreLeftAlone() {
        Replica r = healthy();
        r.moveTo(ReplicaState.RECOVERING, "x", T0);
        assertNull(detector.evaluate(r, spec, new MetricsWindow.Totals(20, 20, 1, 1), T0.plusSeconds(100), false));
        r.moveTo(ReplicaState.STOPPED_BY_OPERATOR, "x", T0);
        assertNull(detector.evaluate(r, spec, new MetricsWindow.Totals(20, 20, 1, 1), T0.plusSeconds(100), false));
    }

    @Test
    void workersAreHealthyWhileRunning() {
        ServiceSpec worker = new ServiceSpec("notification", 1, CheckType.PROCESS, "/health", null, null, 30, 1000,
                false, false, null);
        Replica r = started();
        assertEquals(ReplicaState.HEALTHY, detector.evaluate(r, worker, QUIET, T0.plusSeconds(1), false).state());
    }

    private Replica healthy() {
        Replica r = started();
        r.recordReading(ok(T0.plusSeconds(10), 10), 1000);
        r.recordReading(ok(T0.plusSeconds(12), 10), 1000);
        r.moveTo(ReplicaState.HEALTHY, "ok", T0.plusSeconds(12));
        return r;
    }
}
