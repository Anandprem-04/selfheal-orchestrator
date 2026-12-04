package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.UUID;

/**
 * One alert, shown as a dashboard popup and grouped into emails.
 *
 * @param id      unique id
 * @param level   INFO, WARNING or CRITICAL
 * @param kind    machine-readable type, for example REPLICA_FAILED or RECOVERED
 * @param service the service concerned, or null for system-wide alerts
 * @param slot    the replica concerned, or null
 * @param title   one line for the popup and the email subject
 * @param message details; never contains captured log lines (SEC-06, SEC-14)
 * @param at      when it was raised
 */
public record Alert(String id, Level level, String kind, String service, String slot, String title, String message,
                    Instant at) {

    public enum Level { INFO, WARNING, CRITICAL }

    public static Alert of(Level level, String kind, String service, String slot, String title, String message,
                           Instant at) {
        return new Alert(UUID.randomUUID().toString(), level, kind, service, slot, title, message, at);
    }
}
