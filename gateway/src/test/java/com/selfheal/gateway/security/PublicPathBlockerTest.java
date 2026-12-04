package com.selfheal.gateway.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicPathBlockerTest {

    private final PublicPathBlocker blocker = new PublicPathBlocker();

    @Test
    void internalPathsAreBlocked() {
        assertTrue(blocker.isBlocked("/internal/instances"));
        assertTrue(blocker.isBlocked("/actuator/env"));
        assertTrue(blocker.isBlocked("/api/payment/actuator/health/liveness"));
        assertTrue(blocker.isBlocked("/api/catalogue/health"));
        assertTrue(blocker.isBlocked("/health.php"));
        assertTrue(blocker.isBlocked("/api/orders/fault/hang"));
        assertTrue(blocker.isBlocked("/fault"));
    }

    @Test
    void trickyPathsAreBlocked() {
        assertTrue(blocker.isBlocked("/API/../actuator"));
        assertTrue(blocker.isBlocked("//internal//x"));
        assertTrue(blocker.isBlocked("/Actuator/"));
        assertTrue(blocker.isBlocked("/a\\b"));
    }

    @Test
    void businessPathsPass() {
        assertFalse(blocker.isBlocked("/api/catalogue/products"));
        assertFalse(blocker.isBlocked("/api/auth/login"));
        assertFalse(blocker.isBlocked("/api/orders/healthy-snacks"));
        assertFalse(blocker.isBlocked("/"));
    }
}
