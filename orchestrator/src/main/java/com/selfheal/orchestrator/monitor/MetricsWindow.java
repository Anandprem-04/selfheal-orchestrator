package com.selfheal.orchestrator.monitor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The gateway's figures for one replica over the last few seconds (default 10), used to
 * decide whether a replica is degraded.
 *
 * <p>Not thread-safe; used by the engine thread only.
 */
public final class MetricsWindow {

    private record Sample(Instant at, long requests, long errors, long totalMs, long maxMs) {
    }

    /** The totals over the window. */
    public record Totals(long requests, long errors, double avgMs, long maxMs) {

        public double errorRate() {
            return requests == 0 ? 0.0 : (double) errors / requests;
        }
    }

    private final Duration length;
    private final Deque<Sample> samples = new ArrayDeque<>();

    public MetricsWindow(Duration length) {
        this.length = length;
    }

    public void add(Instant at, long requests, long errors, long totalMs, long maxMs) {
        samples.addLast(new Sample(at, requests, errors, totalMs, maxMs));
        trim(at);
    }

    public Totals totals(Instant now) {
        trim(now);
        long requests = 0;
        long errors = 0;
        long total = 0;
        long max = 0;
        for (Sample s : samples) {
            requests += s.requests();
            errors += s.errors();
            total += s.totalMs();
            max = Math.max(max, s.maxMs());
        }
        return new Totals(requests, errors, requests == 0 ? 0.0 : (double) total / requests, max);
    }

    private void trim(Instant now) {
        Instant cutoff = now.minus(length);
        while (!samples.isEmpty() && samples.peekFirst().at().isBefore(cutoff)) {
            samples.pollFirst();
        }
    }
}
