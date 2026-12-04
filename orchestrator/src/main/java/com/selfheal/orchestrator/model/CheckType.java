package com.selfheal.orchestrator.model;

import java.util.Locale;

/** How a replica is checked, chosen with the label {@code selfheal.check}. */
public enum CheckType {
    /** Call the health URL; only 2xx within the timeout, without a redirect, is healthy. */
    HTTP,
    /** Open a connection to the port; success is healthy. */
    TCP,
    /** No active check; only crashes reported by Docker are acted on. For workers. */
    PROCESS;

    /** Reads a label value; returns null when the value is not one of http, tcp or process. */
    public static CheckType parse(String value) {
        if (value == null) {
            return null;
        }
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "http":
                return HTTP;
            case "tcp":
                return TCP;
            case "process":
                return PROCESS;
            default:
                return null;
        }
    }
}
