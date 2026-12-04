package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Spots slow problems that never trip the crash-loop brake, and alerts only; it never
 * acts (architecture Part 12.3, "predict failures").
 *
 * <ul>
 *   <li>4 or more restarts of one replica within 24 hours: probably a slow memory leak
 *       (EC-32).</li>
 *   <li>Memory above 90% of the limit in three readings in a row: an out-of-memory kill
 *       is coming.</li>
 * </ul>
 * Each kind of alert is sent at most once per period per replica.
 */
public final class TrendWatcher {

    private final SelfHealProperties.Brakes brakes;
    private final double memoryFraction;
    private final CrashLoopGuard restarts;
    private final Map<String, Instant> lastRestartAlert = new HashMap<>();
    private final Map<String, Instant> lastMemoryAlert = new HashMap<>();

    public TrendWatcher(SelfHealProperties.Brakes brakes, double memoryFraction, CrashLoopGuard restarts) {
        this.brakes = brakes;
        this.memoryFraction = memoryFraction;
        this.restarts = restarts;
    }

    /** Returns an alert message when the replica restarts too often, otherwise empty. */
    public synchronized Optional<String> restartTrend(String slot, Instant now) {
        Duration window = Duration.ofHours(brakes.getTrendWindowHours());
        int count = restarts.countSince(slot, now.minus(window));
        if (count < brakes.getTrendRestarts()) {
            return Optional.empty();
        }
        Instant last = lastRestartAlert.get(slot);
        if (last != null && now.isBefore(last.plus(window))) {
            return Optional.empty();
        }
        lastRestartAlert.put(slot, now);
        return Optional.of(slot + " was restarted " + count + " times in " + brakes.getTrendWindowHours()
                + " hours. This often means a slow memory leak or a resource running out; check the service.");
    }

    /**
     * @param highInRow how many readings in a row were above the limit (kept on the replica)
     * @return an alert message when memory has stayed high, otherwise empty
     */
    public synchronized Optional<String> memoryTrend(String slot, double memoryMb, long limitBytes, int highInRow, Instant now) {
        if (limitBytes <= 0 || highInRow < 3) {
            return Optional.empty();
        }
        Instant last = lastMemoryAlert.get(slot);
        if (last != null && now.isBefore(last.plus(Duration.ofHours(1)))) {
            return Optional.empty();
        }
        lastMemoryAlert.put(slot, now);
        double limitMb = limitBytes / (1024.0 * 1024.0);
        return Optional.of(String.format(java.util.Locale.ROOT,
                "%s uses %.0f MB of its %.0f MB memory limit (above %.0f%% for three readings). It may soon be killed for memory.",
                slot, memoryMb, limitMb, memoryFraction * 100));
    }

    public boolean isMemoryHigh(double memoryMb, long limitBytes) {
        return limitBytes > 0 && memoryMb * 1024 * 1024 > memoryFraction * limitBytes;
    }
}
