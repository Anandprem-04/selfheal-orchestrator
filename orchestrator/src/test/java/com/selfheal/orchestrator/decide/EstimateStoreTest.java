package com.selfheal.orchestrator.decide;

import com.selfheal.orchestrator.config.SelfHealProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EstimateStoreTest {

    private final List<EstimateStore.Row> saved = new ArrayList<>();
    private final EstimateStore store = new EstimateStore(new SelfHealProperties().getCost(), saved::add);

    @Test
    void firstGuesses() {
        assertEquals(2.0, store.get("s", "REROUTE").expectedSeconds(), 0.001);
        assertEquals(0.95, store.get("s", "REROUTE").successChance(), 0.001);
        assertEquals(20.0, store.get("s", "RESTART").expectedSeconds(), 0.001, "configured default before start-up is measured");
        assertEquals(24.0, store.get("s", "REPLACE").expectedSeconds(), 0.001, "restart time plus 4 s");
    }

    @Test
    void successMovesTimeTowardsMeasurementAndRaisesChance() {
        store.recordSuccess("s", "RESTART", 10.0);
        Estimate e = store.get("s", "RESTART");
        assertEquals(0.7 * 20 + 0.3 * 10, e.expectedSeconds(), 0.001);
        assertEquals(0.9 + 0.1 * (0.99 - 0.9), e.successChance(), 0.0001);
        assertEquals(1, e.samples());
        assertEquals(1, saved.size(), "every change is saved");
    }

    @Test
    void failureHalvesChanceButNeverBelowFloor() {
        for (int i = 0; i < 20; i++) {
            store.recordFailure("s", "RESTART");
        }
        assertEquals(EstimateStore.MIN_CHANCE, store.get("s", "RESTART").successChance(), 0.0001);
    }

    @Test
    void savedRowsAreLoaded() {
        store.load(List.of(new EstimateStore.Row("payment", "RESTART", 12.0, 0.8, 7)));
        assertEquals(12.0, store.get("payment", "RESTART").expectedSeconds(), 0.001);
        assertEquals(16.0, store.get("payment", "REPLACE").expectedSeconds(), 0.001);
    }
}
