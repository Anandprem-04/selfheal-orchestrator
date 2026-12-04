package com.selfheal.orchestrator.model;

/** The state of a whole service, worked out from its replicas (architecture document, Part 2.3). */
public enum ServiceState {
    HEALTHY("healthy"),
    DEGRADED("degraded"),
    DOWN("down"),
    STARTING("starting"),
    DEPLOYING("deploying"),
    OBSERVE_ONLY("observe-only"),
    UNKNOWN("unknown");

    private final String label;

    ServiceState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
