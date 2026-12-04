package com.selfheal.orchestrator.discovery;

import com.selfheal.orchestrator.model.CheckType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks every {@code selfheal.*} label value (edge case EC-22).
 *
 * <p>Any error puts the service in observe-only: it is watched and shown with the
 * error, but never repaired, because guessing a default for a broken value could
 * cause endless wrong repairs.
 */
public final class LabelValidator {

    private static final Set<String> KNOWN = Set.of(
            Labels.SCHEMA, Labels.ENABLED, Labels.WEIGHT, Labels.CHECK, Labels.HEALTH_PATH, Labels.HEALTH_PORT,
            Labels.ROUTE, Labels.STARTUP_GRACE, Labels.LATENCY_LIMIT, Labels.STATEFUL, Labels.LOGS_CAPTURE,
            Labels.SCALE_MAX);

    /**
     * @param labels        all labels of one container
     * @param exposedPorts  ports the container exposes, used when no health port is given
     * @param replicaCount  how many replicas the service has now, for the scale.max rule
     * @return one plain-language message per problem; empty when everything is valid
     */
    public List<String> validate(Map<String, String> labels, Set<Integer> exposedPorts, int replicaCount) {
        List<String> errors = new ArrayList<>();
        for (String key : labels.keySet()) {
            if (key.startsWith("selfheal.") && !KNOWN.contains(key)) {
                errors.add("Unknown label " + key + " (check the spelling)");
            }
        }
        String schema = labels.get(Labels.SCHEMA);
        if (schema != null && !Labels.SUPPORTED_SCHEMA.equals(schema.trim())) {
            errors.add(Labels.SCHEMA + " is " + schema + ", but only version " + Labels.SUPPORTED_SCHEMA + " is supported");
        }
        range(labels, Labels.WEIGHT, 1, 5, errors);
        range(labels, Labels.STARTUP_GRACE, 0, 600, errors);
        range(labels, Labels.LATENCY_LIMIT, 50, 60_000, errors);
        range(labels, Labels.HEALTH_PORT, 1, 65_535, errors);
        bool(labels, Labels.ENABLED, errors);
        bool(labels, Labels.STATEFUL, errors);
        bool(labels, Labels.LOGS_CAPTURE, errors);

        String checkValue = labels.get(Labels.CHECK);
        CheckType check = CheckType.parse(checkValue);
        if (checkValue != null && check == null) {
            errors.add(Labels.CHECK + " must be http, tcp or process, got: " + checkValue);
        }
        String path = labels.get(Labels.HEALTH_PATH);
        if (path != null && (!path.startsWith("/") || path.contains(" ") || path.contains(".."))) {
            errors.add(Labels.HEALTH_PATH + " must start with / and contain no spaces, got: " + path);
        }
        String route = labels.get(Labels.ROUTE);
        if (route != null) {
            String r = route.trim();
            if (!r.startsWith("/") || r.contains("..") || r.contains("//") || r.contains("*") || r.contains(" ")) {
                errors.add(Labels.ROUTE + " must be a plain path such as /api/orders, got: " + route);
            } else if (r.equals("/internal") || r.startsWith("/internal/") || r.startsWith("/actuator")) {
                errors.add(Labels.ROUTE + " may not use /internal or /actuator, got: " + route);
            }
        }
        boolean needsPort = check != CheckType.PROCESS || route != null;
        if (needsPort && labels.get(Labels.HEALTH_PORT) == null && exposedPorts.size() != 1) {
            errors.add(Labels.HEALTH_PORT + " is missing and the container exposes "
                    + (exposedPorts.isEmpty() ? "no port" : exposedPorts.size() + " ports " + exposedPorts)
                    + "; set it to the port the service listens on");
        }
        String scaleMax = labels.get(Labels.SCALE_MAX);
        if (scaleMax != null) {
            Integer max = LabelReader.intOrNull(scaleMax);
            if (max == null || max < 1) {
                errors.add(Labels.SCALE_MAX + " must be a whole number of at least 1, got: " + scaleMax);
            } else if (max < replicaCount) {
                errors.add(Labels.SCALE_MAX + " is " + max + " but the service already has " + replicaCount + " replicas");
            }
        }
        return errors;
    }

    private static void range(Map<String, String> labels, String key, int min, int max, List<String> errors) {
        String value = labels.get(key);
        if (value == null) {
            return;
        }
        Integer parsed = LabelReader.intOrNull(value);
        if (parsed == null || parsed < min || parsed > max) {
            errors.add(key + " must be a whole number from " + min + " to " + max + ", got: " + value);
        }
    }

    private static void bool(Map<String, String> labels, String key, List<String> errors) {
        String value = labels.get(key);
        if (value == null) {
            return;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (!v.equals("true") && !v.equals("false")) {
            errors.add(key + " must be \"true\" or \"false\", got: " + value);
        }
    }
}
