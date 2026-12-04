package com.selfheal.gateway.resilience;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * One {@link InstanceCircuitBreaker} per replica id, created when first needed.
 *
 * <p>The clock is passed in, so tests can move time forward without waiting.
 */
public final class CircuitBreakers {

    private final Map<String, InstanceCircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final int failureThreshold;
    private final long openMillis;
    private final LongSupplier clock;

    public CircuitBreakers(int failureThreshold, long openMillis, LongSupplier clock) {
        this.failureThreshold = failureThreshold;
        this.openMillis = openMillis;
        this.clock = clock;
    }

    public boolean allowRequest(String instanceId) {
        return breaker(instanceId).allowRequest(clock.getAsLong());
    }

    public void recordSuccess(String instanceId) {
        breaker(instanceId).recordSuccess();
    }

    public void recordFailure(String instanceId) {
        breaker(instanceId).recordFailure(clock.getAsLong());
    }

    /** Current state of every known breaker, for the control port's status page. */
    public Map<String, String> states() {
        Map<String, String> result = new TreeMap<>();
        long now = clock.getAsLong();
        breakers.forEach((id, breaker) -> result.put(id, breaker.state(now).name()));
        return result;
    }

    private InstanceCircuitBreaker breaker(String instanceId) {
        return breakers.computeIfAbsent(instanceId, id -> new InstanceCircuitBreaker(failureThreshold, openMillis));
    }
}
