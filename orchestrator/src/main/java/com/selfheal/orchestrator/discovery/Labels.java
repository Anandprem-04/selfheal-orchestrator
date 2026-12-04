package com.selfheal.orchestrator.discovery;

/** The names of every label the orchestrator reads (architecture Part 4.1). */
public final class Labels {

    public static final String SCHEMA = "selfheal.schema";
    public static final String ENABLED = "selfheal.enabled";
    public static final String WEIGHT = "selfheal.weight";
    public static final String CHECK = "selfheal.check";
    public static final String HEALTH_PATH = "selfheal.health.path";
    public static final String HEALTH_PORT = "selfheal.health.port";
    public static final String ROUTE = "selfheal.route";
    public static final String STARTUP_GRACE = "selfheal.startup.grace";
    public static final String LATENCY_LIMIT = "selfheal.latency.limit";
    public static final String STATEFUL = "selfheal.stateful";
    public static final String LOGS_CAPTURE = "selfheal.logs.capture";
    public static final String SCALE_MAX = "selfheal.scale.max";

    /** The only label format this version understands. */
    public static final String SUPPORTED_SCHEMA = "1";

    public static final String COMPOSE_PROJECT = "com.docker.compose.project";
    public static final String COMPOSE_SERVICE = "com.docker.compose.service";

    private Labels() {
    }
}
