package com.selfheal.orchestrator.model;

/**
 * The state of one replica (architecture document, Part 6.1).
 *
 * <p>Only {@link #HEALTHY} replicas receive customer traffic, with one exception:
 * when no replica of a service is healthy, {@link #DEGRADED} ones are used rather
 * than sending nothing (see recover/RoutingUpdater).
 */
public enum ReplicaState {
    /** Started, still inside its start-up grace period. */
    STARTING("starting"),
    /** Passing its checks. */
    HEALTHY("healthy"),
    /** Answering, but too slowly or with too many errors. */
    DEGRADED("degraded"),
    /** Crashed, killed for memory, or 3 checks in a row got no good answer. */
    FAILED("failed"),
    /** A repair is running. */
    RECOVERING("recovering"),
    /** A person stopped it on purpose. Never repaired. */
    STOPPED_BY_OPERATOR("stopped-by-operator"),
    /** Never became healthy, crash loop, or failing new version. Healing stopped until a person acts. */
    NEEDS_ATTENTION("needs-attention"),
    /** A worker (process check) that exited with code 0: it finished its job. */
    FINISHED("finished");

    private final String label;

    ReplicaState(String label) {
        this.label = label;
    }

    /** The lower-case name used in JSON and on the dashboard. */
    public String label() {
        return label;
    }

    /** True for states in which the orchestrator must not start a repair on its own. */
    public boolean isHandsOff() {
        return this == STOPPED_BY_OPERATOR || this == FINISHED || this == NEEDS_ATTENTION || this == RECOVERING;
    }

    /** True for states that count as "broken" for the shared-failure brake. */
    public boolean isBroken() {
        return this == FAILED || this == DEGRADED;
    }
}
