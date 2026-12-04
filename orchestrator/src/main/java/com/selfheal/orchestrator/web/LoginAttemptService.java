package com.selfheal.orchestrator.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Locks a dashboard login for 15 minutes after 5 wrong passwords (security risk SEC-09).
 *
 * <p>The lock is per user name <b>and</b> client address. Locking per user name alone
 * would let anyone lock the real admin out by typing wrong passwords on purpose.
 */
public final class LoginAttemptService {

    private record Attempts(int failures, Instant lockedUntil) {
    }

    private final int maxFailures;
    private final Duration lockTime;
    private final Clock clock;
    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

    public LoginAttemptService(int maxFailures, Duration lockTime, Clock clock) {
        this.maxFailures = maxFailures;
        this.lockTime = lockTime;
        this.clock = clock;
    }

    public boolean isLocked(String username, String address) {
        Attempts a = attempts.get(key(username, address));
        return a != null && a.lockedUntil() != null && clock.instant().isBefore(a.lockedUntil());
    }

    /** @return true when this failure locked the login */
    public boolean failed(String username, String address) {
        String key = key(username, address);
        Attempts next = attempts.compute(key, (k, old) -> {
            Instant now = clock.instant();
            int failures = (old == null || (old.lockedUntil() != null && !now.isBefore(old.lockedUntil()))) ? 1 : old.failures() + 1;
            return new Attempts(failures, failures >= maxFailures ? now.plus(lockTime) : null);
        });
        if (attempts.size() > 10_000) {
            attempts.entrySet().removeIf(e -> e.getValue().lockedUntil() == null);
        }
        return next.lockedUntil() != null;
    }

    public void succeeded(String username, String address) {
        attempts.remove(key(username, address));
    }

    private static String key(String username, String address) {
        return (username == null ? "" : username.trim().toLowerCase(java.util.Locale.ROOT)) + "|" + address;
    }
}
