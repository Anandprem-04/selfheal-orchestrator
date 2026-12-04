package com.selfheal.orchestrator.decide;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.recover.action.ReplaceAction;
import com.selfheal.orchestrator.recover.action.RerouteAction;
import com.selfheal.orchestrator.recover.action.RestartAction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks the worked examples of the cost model (architecture Part 6.5) with the default settings. */
class CostModelTest {

    private final SelfHealProperties settings = new SelfHealProperties();
    private final List<EstimateStore.Row> saved = new ArrayList<>();
    private final EstimateStore estimates = new EstimateStore(settings.getCost(), saved::add);
    private final RestartAction restart = new RestartAction(5);
    private final DecisionEngine engine = new DecisionEngine(
            List.of(new RerouteAction(1, restart), restart, new ReplaceAction(8)),
            new CostModel(1.0, 30.0), estimates);

    private static DecisionInput payment(int attempt, int failedRestarts, boolean sibling) {
        return new DecisionInput("payment", 5, false, true, attempt, failedRestarts, FailureType.NO_ANSWER,
                sibling, "payment-2 healthy at 22% CPU", null, true);
    }

    @Test
    void frozenPaymentReplicaIsRerouted() {
        estimates.observeStartup("payment", 18.0);          // restart T = 18 + 1 = 19 s
        DecisionEngine.Decision d = engine.decide(payment(1, 0, true));
        assertEquals(18.5, d.options().get(0).total(), 0.001);   // reroute: 1 + 5*1*2 + 0.05*150
        assertEquals(115.0, d.options().get(1).total(), 0.001);  // restart: 5 + 5*1*19 + 0.10*150
        assertFalse(d.options().get(2).possible(), "replace only after a failed restart");
        assertEquals("REROUTE", d.chosen().action());
    }

    @Test
    void afterAFailedRestartReplaceWins() {
        estimates.observeStartup("payment", 18.0);
        estimates.recordFailure("payment", "RESTART");           // p: 0.9 -> 0.45
        DecisionEngine.Decision d = engine.decide(payment(2, 1, true));
        assertFalse(d.options().get(0).possible(), "reroute is only for the first attempt");
        assertEquals(182.5, d.options().get(1).total(), 0.001);  // 5 + 95 + 0.55*150
        assertEquals(138.0, d.options().get(2).total(), 0.001);  // 8 + 5*1*23 + 0.10*150
        assertEquals("REPLACE", d.chosen().action());
    }

    @Test
    void workerWithoutSiblingsIsRestarted() {
        estimates.observeStartup("notification", 2.5);           // T = 3.5 s
        DecisionEngine.Decision d = engine.decide(new DecisionInput("notification", 1, false, false, 1, 0,
                FailureType.CRASH, false, "only replica", null, true));
        assertEquals(11.5, d.chosen().total(), 0.001);           // 5 + 1*1*3.5 + 0.10*30
        assertEquals("RESTART", d.chosen().action());
    }

    @Test
    void statefulServiceIsNeverReplaced() {
        DecisionEngine.Decision d = engine.decide(new DecisionInput("db", 5, true, false, 2, 1,
                FailureType.CRASH, false, "only replica", null, true));
        assertFalse(d.options().get(2).possible());
        assertTrue(d.options().get(2).why().contains("stateful"));
        assertEquals("RESTART", d.chosen().action());
    }

    @Test
    void cloneRefusalBlocksReplace() {
        DecisionEngine.Decision d = engine.decide(new DecisionInput("x", 3, false, false, 2, 1,
                FailureType.CRASH, false, "", "runs in privileged mode", true));
        assertFalse(d.options().get(2).possible());
        assertTrue(d.options().get(2).why().contains("privileged"));
    }

    @Test
    void noPossibleActionGivesNoChoice() {
        DecisionEngine failing = new DecisionEngine(List.of(new ReplaceAction(8)), new CostModel(1, 30), estimates);
        assertNull(failing.decide(payment(1, 0, true)).chosen());
    }
}
