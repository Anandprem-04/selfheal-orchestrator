package com.selfheal.orchestrator.monitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Reads the figures the gateway sends every 2 seconds to {@code POST /internal/metrics}
 * and hands them to the engine.
 *
 * <p>The endpoint itself (api/InternalController) checks the control token first, so a
 * broken-into service cannot send fake figures (SEC-04).
 */
public final class MetricsReceiver {

    /** The figures of one replica over one reporting window. */
    public record ReplicaMetrics(String slot, long requests, long errors, long totalMs, long maxMs) {
    }

    private final Consumer<List<ReplicaMetrics>> sink;

    public MetricsReceiver(Consumer<List<ReplicaMetrics>> sink) {
        this.sink = sink;
    }

    /**
     * @param body the JSON body as a map: {"window_ms":2000,"instances":[{"id":..,"requests":..,"errors":..,"total_ms":..,"max_ms":..}]}
     * @return how many replicas were read
     */
    public int accept(Map<String, Object> body) {
        Object instances = body.get("instances");
        if (!(instances instanceof List<?> list)) {
            throw new IllegalArgumentException("expected an \"instances\" list");
        }
        List<ReplicaMetrics> metrics = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> m && m.get("id") instanceof String id) {
                metrics.add(new ReplicaMetrics(id, number(m.get("requests")), number(m.get("errors")),
                        number(m.get("total_ms")), number(m.get("max_ms"))));
            }
        }
        sink.accept(metrics);
        return metrics.size();
    }

    private static long number(Object value) {
        return value instanceof Number n ? Math.max(0, n.longValue()) : 0;
    }
}
