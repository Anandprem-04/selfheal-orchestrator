package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.Map;

/**
 * One container event from the platform, for example "payment-1 died with exit code 137".
 *
 * @param type        what happened
 * @param containerId full container ID
 * @param name        container name at the time of the event
 * @param attributes  extra details from the platform (exitCode, signal, labels)
 * @param at          when it happened
 */
public record PlatformEvent(Type type, String containerId, String name, Map<String, String> attributes, Instant at) {

    public enum Type { CREATE, START, RESTART, DIE, KILL, STOP, OOM, DESTROY, PAUSE, UNPAUSE, RENAME, OTHER }

    public PlatformEvent {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    public Integer exitCode() {
        String value = attributes.get("exitCode");
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public String project() {
        return attributes.get("com.docker.compose.project");
    }

    public String service() {
        return attributes.get("com.docker.compose.service");
    }
}
