package com.selfheal.orchestrator.recover;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.CostModel;
import com.selfheal.orchestrator.decide.DecisionEngine;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.detect.CrashLoopGuard;
import com.selfheal.orchestrator.detect.SharedFailureBrake;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.notify.AlertService;
import com.selfheal.orchestrator.notify.LogCapture;
import com.selfheal.orchestrator.recover.action.ReplaceAction;
import com.selfheal.orchestrator.recover.action.RerouteAction;
import com.selfheal.orchestrator.recover.action.RestartAction;
import com.selfheal.orchestrator.store.InMemoryRecordStore;
import com.selfheal.orchestrator.store.Records;
import com.selfheal.orchestrator.support.FakePlatform;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A whole repair, from decision to result, against a pretend Docker. The state writer
 * applies changes at once, standing in for the engine thread.
 */
class RecoveryExecutorTest {

    private final SelfHealProperties settings = new SelfHealProperties();
    private final ServiceRegistry registry = Fixtures.registry();
    private final FakePlatform platform = new FakePlatform();
    private final InMemoryRecordStore store = new InMemoryRecordStore();
    private final Clock clock = Clock.systemUTC();
    private final List<String> states = new ArrayList<>();
    private SharedFailureBrake sharedBrake;
    private CrashLoopGuard crashLoop;
    private RecoveryExecutor executor;

    @BeforeEach
    void setUp() {
        settings.getRecovery().setDrainSeconds(0);
        settings.getRecovery().setExtraSecondsAfterGrace(1);
        sharedBrake = new SharedFailureBrake(settings.getBrakes());
        crashLoop = new CrashLoopGuard(settings.getBrakes());
        EstimateStore estimates = new EstimateStore(settings.getCost(), store::saveEstimate);
        RestartAction restart = new RestartAction(5);
        DecisionEngine decisions = new DecisionEngine(List.of(new RerouteAction(1, restart), restart, new ReplaceAction(8)),
                new CostModel(1, 30), estimates);
        AlertService alerts = new AlertService(List.of(), store, clock, Duration.ofSeconds(60));
        ReplicaStateWriter writer = new ReplicaStateWriter() {
            @Override
            public void markRecovering(String slot, String incidentId, String action) {
                states.add("recovering " + action);
                registry.bySlot(slot).ifPresent(r -> r.moveTo(ReplicaState.RECOVERING, action, clock.instant()));
            }

            @Override
            public void markRecovered(String slot, String note) {
                states.add("recovered");
                registry.bySlot(slot).ifPresent(r -> r.moveTo(ReplicaState.HEALTHY, note, clock.instant()));
            }

            @Override
            public void markNeedsAttention(String slot, String reason, FailureType type) {
                states.add("needs-attention: " + reason);
                registry.bySlot(slot).ifPresent(r -> r.moveTo(ReplicaState.NEEDS_ATTENTION, reason, clock.instant()));
            }

            @Override
            public void closeIncident(String slot) {
                states.add("closed");
            }
        };
        executor = new RecoveryExecutor(registry, platform, decisions, estimates, new ActionJournal(store, clock), store,
                alerts, sharedBrake, crashLoop, new LogCapture(platform, store, clock), writer, Runnable::run, settings, clock);
    }

    /** Adds a replica whose grace is 0 s, so a repair has 1 s to succeed. */
    private Replica replica(String id, int n, ReplicaState state) {
        Map<String, String> labels = new java.util.HashMap<>(Fixtures.labels("payment", "/api/payments", "5"));
        labels.put("selfheal.startup.grace", "0");
        ContainerInfo c = Fixtures.container(id, "payment", n, "running", 0, labels, "172.20.0." + (10 + n));
        platform.put(c);
        Replica r = registry.upsert(c, Fixtures.T0).replica();
        r.moveTo(state, "test", Fixtures.T0);
        return r;
    }

    /** Makes the replica pass two checks right after the restart, as a real healthy service would. */
    private void healOnRestart(Replica r) {
        platform.onRestart = () -> {
            Instant now = Instant.now().plusMillis(5);
            r.recordReading(HealthReading.passed(now, 200, 5, Map.of(), "1.0.0"), 1000);
            r.recordReading(HealthReading.passed(now, 200, 5, Map.of(), "1.0.0"), 1000);
        };
    }

    @Test
    void frozenReplicaWithHealthySiblingIsReroutedThenRestarted() {
        Replica broken = replica("p1", 1, ReplicaState.FAILED);
        replica("p2", 2, ReplicaState.HEALTHY);
        healOnRestart(broken);
        executor.runIncident("inc-1", broken.slot(), FailureType.NO_ANSWER, "no answer", Instant.now(), Instant.now());
        assertEquals(List.of("recovering REROUTE", "recovered"), states);
        assertEquals(List.of("restart p1"), platform.commands);
        Records.Decision decision = store.recentDecisions("payment", 1).get(0);
        assertEquals("REROUTE", decision.chosenAction());
        assertEquals("SUCCEEDED", decision.outcome());
        assertEquals(3, decision.options().size(), "every option is saved with its cost");
    }

    @Test
    void failedRestartLeadsToReplace() {
        Replica broken = replica("p1", 1, ReplicaState.FAILED);
        platform.onStart = () -> {
            Instant now = Instant.now().plusMillis(5);
            broken.recordReading(HealthReading.passed(now, 200, 5, Map.of(), "1.0.0"), 1000);
            broken.recordReading(HealthReading.passed(now, 200, 5, Map.of(), "1.0.0"), 1000);
        };
        executor.runIncident("inc-2", broken.slot(), FailureType.CRASH, "exit 1", Instant.now(), Instant.now());
        assertEquals("restart p1", platform.commands.get(0), "first attempt: restart");
        assertTrue(platform.commands.contains("clone p1 as selfheal-payment-1"), platform.commands.toString());
        assertTrue(platform.commands.contains("remove p1"), "old container removed after the clone is healthy");
        assertEquals("recovered", states.get(states.size() - 1));
        List<Records.Decision> decisions = store.recentDecisions("payment", 5);
        assertEquals("REPLACE", decisions.get(0).chosenAction());
        assertEquals("RESTART", decisions.get(1).chosenAction());
        assertEquals("FAILED", decisions.get(1).outcome());
    }

    @Test
    void statefulServiceEndsInNeedsAttentionAfterThreeRestarts() {
        Replica broken = replica("db1", 1, ReplicaState.FAILED);
        registry.group("payment").get().spec(new com.selfheal.orchestrator.model.ServiceSpec("payment", 5,
                com.selfheal.orchestrator.model.CheckType.TCP, "/health", 5432, null, 0, 1000, true, false, null));
        executor.runIncident("inc-3", broken.slot(), FailureType.CRASH, "exit 1", Instant.now(), Instant.now());
        assertEquals(3, platform.commands.stream().filter(c -> c.startsWith("restart")).count());
        assertTrue(states.get(states.size() - 1).startsWith("needs-attention"), states.toString());
    }

    @Test
    void crashLoopStopsHealing() {
        Replica broken = replica("p1", 1, ReplicaState.FAILED);
        for (int i = 0; i < 3; i++) {
            crashLoop.record(broken.slot(), clock.instant());
        }
        executor.runIncident("inc-4", broken.slot(), FailureType.CRASH, "exit 1", Instant.now(), Instant.now());
        assertTrue(platform.commands.isEmpty());
        assertTrue(states.get(0).contains("crash loop"), states.toString());
        assertEquals("SKIPPED", store.recentDecisions("payment", 1).get(0).outcome());
    }

    @Test
    void sharedBrakeSkipsTheRepair() {
        Replica broken = replica("p1", 1, ReplicaState.FAILED);
        sharedBrake.onBroken("a", clock.instant(), 3);
        sharedBrake.onBroken("b", clock.instant(), 3);
        executor.runIncident("inc-5", broken.slot(), FailureType.NO_ANSWER, "no answer", Instant.now(), Instant.now());
        assertTrue(platform.commands.isEmpty());
        assertEquals(List.of("closed"), states);
    }
}
