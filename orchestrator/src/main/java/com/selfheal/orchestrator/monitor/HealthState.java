package com.selfheal.orchestrator.monitor;

import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.store.Records;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The latest readings of every replica, kept in memory (architecture Part 5.2).
 *
 * <p>Health check results go straight into each {@link Replica}'s counters. The gateway's
 * request figures go into a 10-second {@link MetricsWindow} per replica. Both are also
 * added up per minute, and once a minute the totals are written to the
 * {@code minute_summary} table; nothing else from the 2-second readings is written to
 * disk.
 *
 * <p>Used by the engine thread only.
 */
public final class HealthState {

    private final Duration windowLength;
    private final Map<String, MetricsWindow> windows = new HashMap<>();
    private final Map<String, MinuteTotals> minutes = new HashMap<>();

    public HealthState(Duration windowLength) {
        this.windowLength = windowLength;
    }

    public void recordReading(Replica replica, HealthReading reading, int latencyLimitMs) {
        replica.recordReading(reading, latencyLimitMs);
        MinuteTotals m = minutes.computeIfAbsent(replica.slot(), k -> new MinuteTotals());
        m.checks++;
        if (!reading.ok()) {
            m.failedChecks++;
        }
        m.responseTotal += reading.responseMs();
        m.responseMax = Math.max(m.responseMax, (int) Math.min(Integer.MAX_VALUE, reading.responseMs()));
    }

    public void recordRequests(String slot, Instant at, long requests, long errors, long totalMs, long maxMs) {
        windows.computeIfAbsent(slot, k -> new MetricsWindow(windowLength)).add(at, requests, errors, totalMs, maxMs);
        MinuteTotals m = minutes.computeIfAbsent(slot, k -> new MinuteTotals());
        m.requests += requests;
        m.errors += errors;
    }

    public MetricsWindow.Totals window(String slot, Instant now) {
        MetricsWindow window = windows.get(slot);
        return window == null ? new MetricsWindow.Totals(0, 0, 0, 0) : window.totals(now);
    }

    /** Builds one summary row per replica for the minute that just ended, and starts counting again. */
    public List<Records.MinuteSummary> drainMinute(Collection<Replica> replicas, Instant minute) {
        List<Records.MinuteSummary> rows = new ArrayList<>();
        for (Replica r : replicas) {
            MinuteTotals m = minutes.remove(r.slot());
            if (m == null) {
                m = new MinuteTotals();
            }
            rows.add(new Records.MinuteSummary(r.slot(), minute, r.service(), r.state().label(), m.checks,
                    m.failedChecks, m.checks == 0 ? null : (double) m.responseTotal / m.checks,
                    m.checks == 0 ? null : m.responseMax, (int) m.requests, (int) m.errors, r.cpuPercent(),
                    r.memoryMb()));
        }
        return rows;
    }

    public void forget(String slot) {
        windows.remove(slot);
        minutes.remove(slot);
    }

    private static final class MinuteTotals {
        int checks;
        int failedChecks;
        long responseTotal;
        int responseMax;
        long requests;
        long errors;
    }
}
