package com.selfheal.gateway.metrics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Counts requests, errors and response times per replica since the last report.
 *
 * <p>An error is a 5xx answer, a timeout or a refused connection. 4xx answers are the
 * customer's mistake, not the replica's, so they are not errors here.
 */
public final class RequestMetrics {

    private final Map<String, Counters> byInstance = new ConcurrentHashMap<>();

    public void record(String instanceId, String service, long elapsedMillis, boolean error) {
        Counters c = byInstance.computeIfAbsent(instanceId, id -> new Counters(service));
        c.requests.increment();
        if (error) {
            c.errors.increment();
        }
        c.totalMillis.add(elapsedMillis);
        c.maxMillis.accumulateAndGet(elapsedMillis, Math::max);
    }

    /** Returns the figures since the last call and starts counting again from zero. */
    public List<Snapshot> drain() {
        List<Snapshot> result = new ArrayList<>();
        for (Map.Entry<String, Counters> entry : byInstance.entrySet()) {
            Counters c = entry.getValue();
            long requests = c.requests.sumThenReset();
            long errors = c.errors.sumThenReset();
            long total = c.totalMillis.sumThenReset();
            long max = c.maxMillis.getAndSet(0);
            if (requests > 0) {
                result.add(new Snapshot(entry.getKey(), c.service, requests, errors, total, max));
            }
        }
        return result;
    }

    /** The figures for one replica over one reporting window. */
    public record Snapshot(String id, String service, long requests, long errors, long totalMillis, long maxMillis) {
    }

    private static final class Counters {
        final String service;
        final LongAdder requests = new LongAdder();
        final LongAdder errors = new LongAdder();
        final LongAdder totalMillis = new LongAdder();
        final AtomicLong maxMillis = new AtomicLong();

        Counters(String service) {
            this.service = service;
        }
    }
}
