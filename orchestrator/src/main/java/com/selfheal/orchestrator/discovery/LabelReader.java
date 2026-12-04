package com.selfheal.orchestrator.discovery;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.ServiceSpec;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads a container's {@code selfheal.*} labels into a {@link ServiceSpec}, filling in
 * the defaults from Part 4.1 of the architecture.
 *
 * <p>The reader never fails: a value it cannot read is replaced by its default. Whether
 * the labels are valid is decided separately by {@link LabelValidator}; a service with
 * invalid labels goes to observe-only, so the defaults filled in here are only used
 * for watching, never for repairs.
 */
public final class LabelReader {

    private final int defaultGraceSeconds;

    public LabelReader(int defaultGraceSeconds) {
        this.defaultGraceSeconds = defaultGraceSeconds;
    }

    public static boolean isEnabled(Map<String, String> labels) {
        return "true".equalsIgnoreCase(labels.getOrDefault(Labels.ENABLED, "").trim());
    }

    public ServiceSpec read(String service, Map<String, String> labels, Set<Integer> exposedPorts) {
        String path = labels.get(Labels.HEALTH_PATH);
        CheckType check = CheckType.parse(labels.get(Labels.CHECK));
        if (check == null) {
            // No label, or an invalid one (which LabelValidator reports): the health contract expects http
            check = CheckType.HTTP;
        }
        Integer port = intOrNull(labels.get(Labels.HEALTH_PORT));
        if (port == null && exposedPorts.size() == 1) {
            port = exposedPorts.iterator().next();
        }
        String route = labels.get(Labels.ROUTE);
        if (route != null) {
            route = route.trim();
            while (route.length() > 1 && route.endsWith("/")) {
                route = route.substring(0, route.length() - 1);
            }
            if (route.isEmpty()) {
                route = null;
            }
        }
        return new ServiceSpec(
                service,
                clamp(intOr(labels.get(Labels.WEIGHT), 3), 1, 5),
                check,
                path == null || path.isBlank() ? "/health" : path.trim(),
                port,
                route,
                clamp(intOr(labels.get(Labels.STARTUP_GRACE), defaultGraceSeconds), 0, 600),
                clamp(intOr(labels.get(Labels.LATENCY_LIMIT), 1000), 50, 60_000),
                bool(labels.get(Labels.STATEFUL)),
                bool(labels.get(Labels.LOGS_CAPTURE)),
                intOrNull(labels.get(Labels.SCALE_MAX)));
    }

    static boolean bool(String value) {
        return value != null && "true".equals(value.trim().toLowerCase(Locale.ROOT));
    }

    static Integer intOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intOr(String value, int fallback) {
        Integer parsed = intOrNull(value);
        return parsed == null ? fallback : parsed;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
