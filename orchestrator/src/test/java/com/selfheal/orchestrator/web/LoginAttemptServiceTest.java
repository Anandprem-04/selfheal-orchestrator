package com.selfheal.orchestrator.web;

import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Dashboard lock-out (security risk SEC-09). */
class LoginAttemptServiceTest {

    @Test
    void lockedAfterFiveWrongPasswordsForFifteenMinutes() {
        Fixtures.MutableClock clock = new Fixtures.MutableClock(Fixtures.T0);
        LoginAttemptService attempts = new LoginAttemptService(5, Duration.ofMinutes(15), clock);
        for (int i = 0; i < 4; i++) {
            assertFalse(attempts.failed("admin", "10.0.0.1"));
        }
        assertTrue(attempts.failed("admin", "10.0.0.1"), "fifth failure locks");
        assertTrue(attempts.isLocked("admin", "10.0.0.1"));
        assertFalse(attempts.isLocked("admin", "10.0.0.2"), "another address is not locked out by an attacker");
        clock.advanceSeconds(15 * 60);
        assertFalse(attempts.isLocked("admin", "10.0.0.1"));
    }

    @Test
    void successResetsTheCount() {
        LoginAttemptService attempts = new LoginAttemptService(5, Duration.ofMinutes(15), new Fixtures.MutableClock(Fixtures.T0));
        for (int i = 0; i < 4; i++) {
            attempts.failed("Admin", "10.0.0.1");
        }
        attempts.succeeded("admin", "10.0.0.1");
        assertFalse(attempts.failed("admin", "10.0.0.1"));
    }
}
