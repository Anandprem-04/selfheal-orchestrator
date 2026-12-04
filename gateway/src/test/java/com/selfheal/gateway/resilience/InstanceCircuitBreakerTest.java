package com.selfheal.gateway.resilience;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceCircuitBreakerTest {

    @Test
    void opensAfterFiveFailuresInARow() {
        InstanceCircuitBreaker breaker = new InstanceCircuitBreaker(5, 30_000);
        for (int i = 0; i < 4; i++) {
            breaker.recordFailure(0);
        }
        assertTrue(breaker.allowRequest(0), "four failures keep it closed");
        breaker.recordFailure(0);
        assertFalse(breaker.allowRequest(1_000), "five failures open it");
        assertEquals(InstanceCircuitBreaker.State.OPEN, breaker.state(1_000));
    }

    @Test
    void successResetsTheCount() {
        InstanceCircuitBreaker breaker = new InstanceCircuitBreaker(5, 30_000);
        for (int i = 0; i < 4; i++) {
            breaker.recordFailure(0);
        }
        breaker.recordSuccess();
        for (int i = 0; i < 4; i++) {
            breaker.recordFailure(0);
        }
        assertTrue(breaker.allowRequest(0));
    }

    @Test
    void halfOpenLetsOneTrialThroughThenClosesOnSuccess() {
        InstanceCircuitBreaker breaker = new InstanceCircuitBreaker(1, 30_000);
        breaker.recordFailure(0);
        assertFalse(breaker.allowRequest(29_999));
        assertTrue(breaker.allowRequest(30_000), "one trial after 30 s");
        assertFalse(breaker.allowRequest(30_001), "only one trial at a time");
        breaker.recordSuccess();
        assertTrue(breaker.allowRequest(30_002));
        assertEquals(InstanceCircuitBreaker.State.CLOSED, breaker.state(30_002));
    }

    @Test
    void failedTrialOpensAgain() {
        InstanceCircuitBreaker breaker = new InstanceCircuitBreaker(1, 30_000);
        breaker.recordFailure(0);
        assertTrue(breaker.allowRequest(30_000));
        breaker.recordFailure(30_000);
        assertFalse(breaker.allowRequest(59_999));
        assertTrue(breaker.allowRequest(60_000));
    }
}
