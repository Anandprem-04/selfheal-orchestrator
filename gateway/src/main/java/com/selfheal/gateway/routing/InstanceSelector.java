package com.selfheal.gateway.routing;

import com.selfheal.gateway.resilience.CircuitBreakers;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Picks the replica for one request.
 *
 * <p>Replicas are used in turn (round robin). A replica is skipped when its circuit
 * breaker is open, or when it already failed this same request (the retry case).
 */
public final class InstanceSelector {

    private final CircuitBreakers breakers;
    private final Map<String, AtomicInteger> counters = new ConcurrentHashMap<>();

    public InstanceSelector(CircuitBreakers breakers) {
        this.breakers = breakers;
    }

    /**
     * @param route   the matched route
     * @param exclude replica ids that must not be chosen, for example the one that just failed
     * @return a replica, or empty when none is available
     */
    public Optional<Instance> select(RouteEntry route, Set<String> exclude) {
        List<Instance> instances = route.instances();
        int size = instances.size();
        if (size == 0) {
            return Optional.empty();
        }
        int start = Math.floorMod(counters.computeIfAbsent(route.service(), k -> new AtomicInteger())
                .getAndIncrement(), size);
        for (int i = 0; i < size; i++) {
            Instance candidate = instances.get((start + i) % size);
            if (!exclude.contains(candidate.id()) && breakers.allowRequest(candidate.id())) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}
