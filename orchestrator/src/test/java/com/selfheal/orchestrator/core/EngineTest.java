package com.selfheal.orchestrator.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.CostModel;
import com.selfheal.orchestrator.decide.DecisionEngine;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.detect.CrashLoopGuard;
import com.selfheal.orchestrator.detect.FailureDetector;
import com.selfheal.orchestrator.detect.SharedFailureBrake;
import com.selfheal.orchestrator.detect.TrendWatcher;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.PlatformEvent;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.monitor.HealthState;
import com.selfheal.orchestrator.notify.AlertService;
import com.selfheal.orchestrator.notify.EmailNotifier;
import com.selfheal.orchestrator.notify.LogCapture;
import com.selfheal.orchestrator.platform.ActionMarkers;
import com.selfheal.orchestrator.preflight.PreflightChecker;
import com.selfheal.orchestrator.recover.ActionJournal;
import com.selfheal.orchestrator.recover.Reconciler;
import com.selfheal.orchestrator.recover.RecoveryExecutor;
import com.selfheal.orchestrator.recover.RoutingUpdater;
import com.selfheal.orchestrator.recover.action.RestartAction;
import com.selfheal.orchestrator.store.InMemoryRecordStore;
import com.selfheal.orchestrator.support.FakePlatform;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The engine's handling of Docker events and readings, called directly on the test
 * thread (in production the same methods run on the engine thread). Repairs are only
 * queued, not run, so each test sees exactly which repairs would start.
 */
class EngineTest {

    private final SelfHealProperties settings = new SelfHealProperties();
    private final Fixtures.MutableClock clock = new Fixtures.MutableClock(Fixtures.T0);
    private final ServiceRegistry registry = Fixtures.registry();
    private final FakePlatform platform = new FakePlatform();
    private final ActionMarkers markers = new ActionMarkers(clock);
    private final InMemoryRecordStore store = new InMemoryRecordStore();
    private final List<Runnable> queuedRepairs = new ArrayList<>();
    private Engine engine;

    @BeforeEach
    void setUp() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        CrashLoopGuard crashLoop = new CrashLoopGuard(settings.getBrakes());
        EstimateStore estimates = new EstimateStore(settings.getCost(), store::saveEstimate);
        AlertService alerts = new AlertService(List.of(), store, clock, Duration.ofSeconds(60));
        RoutingUpdater routing = new RoutingUpdater(registry, "http://127.0.0.1:1", "token-0123456789abcdef", new ObjectMapper());
        engine = new Engine(settings, clock, registry, platform, markers, new HealthState(Duration.ofSeconds(10)),
                new FailureDetector(settings.getChecks(), settings.getDetector()), brake, crashLoop,
                new TrendWatcher(settings.getBrakes(), 0.9, crashLoop), alerts,
                new EmailNotifier(settings.getNotify(), null, clock), routing, estimates, store,
                new Reconciler(platform, store, "selfheal", clock),
                new PreflightChecker(List.of(), platform, null, "orchestrator", clock), Executors.newSingleThreadExecutor());
        RestartAction restart = new RestartAction(5);
        RecoveryExecutor recovery = new RecoveryExecutor(registry, platform,
                new DecisionEngine(List.of(restart), new CostModel(1, 30), estimates), estimates,
                new ActionJournal(store, clock), store, alerts, brake, crashLoop, new LogCapture(platform, store, clock),
                engine, queuedRepairs::add, settings, clock);
        engine.connect(recovery, null, null);
        engine.warmUpEnds(Fixtures.T0);
    }

    private ContainerInfo container(String id, int n, String status, int exitCode) {
        return Fixtures.container(id, "catalogue", n, status, exitCode, Fixtures.labels("catalogue", "/api/catalogue", "3"),
                "172.20.0." + (4 + n));
    }

    private Replica replica(String slot) {
        return registry.bySlot(slot).orElseThrow();
    }

    private static PlatformEvent event(PlatformEvent.Type type, String id, String exitCode) {
        return new PlatformEvent(type, id, "", exitCode == null ? Map.of() : Map.of("exitCode", exitCode), Fixtures.T0);
    }

    @Test
    void startUpSortsContainersByWhatHappenedToThem() {
        engine.applySync(List.of(container("c1", 1, "running", 0), container("c2", 2, "exited", 0),
                container("c3", 3, "exited", 1)), true);
        assertEquals(ReplicaState.STARTING, replica("selfheal-catalogue-1").state());
        assertEquals(ReplicaState.STOPPED_BY_OPERATOR, replica("selfheal-catalogue-2").state(), "clean exit: left alone");
        assertEquals(ReplicaState.FAILED, replica("selfheal-catalogue-3").state(), "crashed while nobody watched");
    }

    @Test
    void crashIsFailedAndRepairIsQueued() {
        engine.applySync(List.of(container("c1", 1, "running", 0)), true);
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "1"));
        Replica r = replica("selfheal-catalogue-1");
        assertEquals(ReplicaState.FAILED, r.state());
        assertEquals(FailureType.CRASH, r.failureType());
        assertNotNull(r.openIncidentId());
        assertEquals(1, queuedRepairs.size());
    }

    @Test
    void stopByAPersonIsNeverRepaired() {
        engine.applySync(List.of(container("c1", 1, "running", 0)), true);
        engine.onKill(event(PlatformEvent.Type.KILL, "c1", null));
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "143"));
        assertEquals(ReplicaState.STOPPED_BY_OPERATOR, replica("selfheal-catalogue-1").state(), "EC-40");
        assertTrue(queuedRepairs.isEmpty());
    }

    @Test
    void chaosKillLooksLikeACrash() {
        engine.applySync(List.of(container("c1", 1, "running", 0)), true);
        markers.markChaosCrash("c1");
        engine.onKill(event(PlatformEvent.Type.KILL, "c1", null));
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "137"));
        assertEquals(ReplicaState.FAILED, replica("selfheal-catalogue-1").state());
    }

    @Test
    void eventsCausedByOwnActionsAreIgnored() {
        engine.applySync(List.of(container("c1", 1, "running", 0)), true);
        markers.markOwnAction("c1");
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "137"));
        assertEquals(ReplicaState.STARTING, replica("selfheal-catalogue-1").state());
        assertTrue(queuedRepairs.isEmpty());
    }

    @Test
    void freezeIsDetectedFromChecksAndRepaired() {
        engine.applySync(List.of(container("c1", 1, "running", 0), container("c2", 2, "running", 0)), true);
        Replica r = replica("selfheal-catalogue-1");
        r.recordReading(HealthReading.passed(clock.instant(), 200, 5, Map.of(), null), 1000);
        r.recordReading(HealthReading.passed(clock.instant(), 200, 5, Map.of(), null), 1000);
        engine.tick();
        assertEquals(ReplicaState.HEALTHY, r.state());
        for (int i = 0; i < 3; i++) {
            r.recordReading(HealthReading.failed(clock.instant(), false, 0, 1000, "no answer within 1000 ms"), 1000);
        }
        engine.tick();
        assertEquals(ReplicaState.FAILED, r.state());
        assertEquals(1, queuedRepairs.size());
    }

    @Test
    void noRepairDuringWarmUp() {
        engine.warmUpEnds(Fixtures.T0.plusSeconds(10));
        engine.applySync(List.of(container("c1", 1, "running", 0)), true);
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "1"));
        assertEquals(ReplicaState.FAILED, replica("selfheal-catalogue-1").state());
        assertTrue(queuedRepairs.isEmpty(), "BP-03: no action in the first 10 seconds");
        clock.advanceSeconds(11);
        engine.tick();
        assertEquals(1, queuedRepairs.size(), "the repair starts as soon as the warm-up ends");
    }

    @Test
    void observeOnlyServiceIsWatchedButNotRepaired() {
        Map<String, String> labels = new java.util.HashMap<>(Fixtures.labels("catalogue", "/api/catalogue", "3"));
        labels.put("selfheal.weight", "11");
        engine.applySync(List.of(Fixtures.container("c1", "catalogue", 1, "running", 0, labels, "172.20.0.5")), true);
        engine.onDie(event(PlatformEvent.Type.DIE, "c1", "1"));
        assertEquals(ReplicaState.FAILED, replica("selfheal-catalogue-1").state());
        assertNull(replica("selfheal-catalogue-1").openIncidentId());
        assertTrue(queuedRepairs.isEmpty(), "EC-22");
    }

    @Test
    void removedContainersLeaveTheRegistry() {
        engine.applySync(List.of(container("c1", 1, "running", 0), container("c2", 2, "running", 0)), true);
        engine.onDestroy(event(PlatformEvent.Type.DESTROY, "c2", null));
        assertTrue(registry.bySlot("selfheal-catalogue-2").isEmpty());
        assertEquals(1, registry.replicaCount());
    }
}
