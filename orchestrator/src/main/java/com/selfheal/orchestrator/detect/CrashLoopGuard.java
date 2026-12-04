package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * The crash-loop brake (architecture Part 6.3).
 *
 * <p>Counts restarts and replacements per replica slot. A replica restarted 3 times in
 * 5 minutes is not restarted again: it is marked needs-attention and one alert is sent.
 * Counting per slot (the container name) means a replace does not reset the count.
 */
public final class CrashLoopGuard {

    private final SelfHealProperties.Brakes settings;
    private final Map<String, Deque<Instant>> restarts = new HashMap<>();

    public CrashLoopGuard(SelfHealProperties.Brakes settings) {
        this.settings = settings;
    }

    public synchronized void record(String slot, Instant at) {
        restarts.computeIfAbsent(slot, k -> new ArrayDeque<>()).addLast(at);
        trim(slot, at);
    }

    /** True when the slot has used up its restarts for the crash-loop window. */
    public synchronized boolean looping(String slot, Instant now) {
        return countSince(slot, now.minus(Duration.ofMinutes(settings.getCrashLoopWindowMinutes()))) >= settings.getCrashLoopRestarts();
    }

    public synchronized int countSince(String slot, Instant since) {
        Deque<Instant> times = restarts.get(slot);
        if (times == null) {
            return 0;
        }
        int count = 0;
        for (Instant t : times) {
            if (!t.isBefore(since)) {
                count++;
            }
        }
        return count;
    }

    /** A person cleared needs-attention: start counting again. */
    public synchronized void reset(String slot) {
        restarts.remove(slot);
    }

    private void trim(String slot, Instant now) {
        Deque<Instant> times = restarts.get(slot);
        Instant cutoff = now.minus(Duration.ofHours(Math.max(1, settings.getTrendWindowHours())));
        while (times != null && !times.isEmpty() && times.peekFirst().isBefore(cutoff)) {
            times.pollFirst();
        }
    }
}
