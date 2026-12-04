package com.selfheal.gateway.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimiterTest {

    @Test
    void burstThenRefill() {
        long[] now = {0};
        RateLimiter limiter = new RateLimiter(10, 20, () -> now[0]);
        for (int i = 0; i < 20; i++) {
            assertTrue(limiter.tryAcquire("1.2.3.4"), "burst request " + i);
        }
        assertFalse(limiter.tryAcquire("1.2.3.4"), "bucket empty");
        assertTrue(limiter.tryAcquire("5.6.7.8"), "other clients are not affected");
        now[0] = 100;
        assertTrue(limiter.tryAcquire("1.2.3.4"), "one token back after 100 ms at 10/s");
        assertFalse(limiter.tryAcquire("1.2.3.4"));
    }

    @Test
    void idleClientsAreForgotten() {
        long[] now = {0};
        RateLimiter limiter = new RateLimiter(10, 10, () -> now[0]);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        now[0] = 6 * 60 * 1000;
        limiter.tryAcquire("b");
        assertEquals(1, limiter.removeIdleBuckets());
        assertEquals(1, limiter.trackedClients());
    }

    @Test
    void tokenComparison() {
        ControlToken token = new ControlToken("0123456789abcdef");
        assertTrue(token.matches("0123456789abcdef"));
        assertFalse(token.matches("0123456789abcdeX"));
        assertFalse(token.matches(null));
    }
}
