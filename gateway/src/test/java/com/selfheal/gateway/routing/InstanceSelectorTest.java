package com.selfheal.gateway.routing;

import com.selfheal.gateway.resilience.CircuitBreakers;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceSelectorTest {

    private final long[] now = {0};
    private final CircuitBreakers breakers = new CircuitBreakers(5, 30_000, () -> now[0]);
    private final InstanceSelector selector = new InstanceSelector(breakers);
    private final RouteEntry route = new RouteEntry("/api/pay", "payment", List.of(
            new Instance("payment-1", "payment", URI.create("http://10.0.0.1:8080")),
            new Instance("payment-2", "payment", URI.create("http://10.0.0.2:8080"))));

    @Test
    void replicasAreUsedInTurn() {
        String first = selector.select(route, Set.of()).orElseThrow().id();
        String second = selector.select(route, Set.of()).orElseThrow().id();
        String third = selector.select(route, Set.of()).orElseThrow().id();
        assertTrue(!first.equals(second), "round robin must alternate");
        assertEquals(first, third);
    }

    @Test
    void openCircuitIsSkipped() {
        for (int i = 0; i < 5; i++) {
            breakers.recordFailure("payment-1");
        }
        for (int i = 0; i < 4; i++) {
            assertEquals("payment-2", selector.select(route, Set.of()).orElseThrow().id());
        }
    }

    @Test
    void excludedReplicaIsSkippedAndEmptyWhenNoneLeft() {
        assertEquals("payment-2", selector.select(route, Set.of("payment-1")).orElseThrow().id());
        assertTrue(selector.select(route, Set.of("payment-1", "payment-2")).isEmpty());
    }

    @Test
    void emptyRouteGivesNothing() {
        assertTrue(selector.select(new RouteEntry("/x", "x", List.of()), Set.of()).isEmpty());
    }
}
