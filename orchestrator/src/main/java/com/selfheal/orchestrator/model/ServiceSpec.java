package com.selfheal.orchestrator.model;

/**
 * The settings of one service, read from its {@code selfheal.*} labels.
 * Defaults are filled in by discovery/LabelReader; see Part 4.1 of the architecture.
 *
 * @param service             compose service name
 * @param weight              importance 1 to 5, used by the cost model
 * @param check               check type
 * @param healthPath          health URL path (http checks)
 * @param healthPort          port to check and to send traffic to; null when it could not be worked out
 * @param route               public path the gateway sends here, or null for internal services
 * @param startupGraceSeconds seconds after start during which failures are ignored
 * @param latencyLimitMs      response time above which a replica is degraded
 * @param stateful            true for databases, caches and queues: restart only, never replace
 * @param logsCapture         save the last 50 log lines, masked, when a replica fails
 * @param scaleMax            highest replica count allowed; reserved for future scaling, may be null
 */
public record ServiceSpec(
        String service,
        int weight,
        CheckType check,
        String healthPath,
        Integer healthPort,
        String route,
        int startupGraceSeconds,
        int latencyLimitMs,
        boolean stateful,
        boolean logsCapture,
        Integer scaleMax) {

    public boolean hasRoute() {
        return route != null && !route.isBlank();
    }
}
