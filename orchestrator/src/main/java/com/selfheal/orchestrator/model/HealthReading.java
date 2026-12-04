package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.Map;

/**
 * The result of one health check of one replica.
 *
 * @param at         when the check finished
 * @param ok         true when the check passed
 * @param reachable  false when there was no answer at all (timeout, refused connection)
 * @param httpStatus status code, or 0 when there was no HTTP answer
 * @param responseMs how long the check took
 * @param error      short reason when the check failed, otherwise null
 * @param data       the fields read from the JSON body (status, version, checks); empty when none
 * @param version    the "version" field of the body, or null
 */
public record HealthReading(
        Instant at,
        boolean ok,
        boolean reachable,
        int httpStatus,
        long responseMs,
        String error,
        Map<String, Object> data,
        String version) {

    public HealthReading {
        data = data == null ? Map.of() : Map.copyOf(data);
    }

    public static HealthReading passed(Instant at, int httpStatus, long responseMs, Map<String, Object> data, String version) {
        return new HealthReading(at, true, true, httpStatus, responseMs, null, data, version);
    }

    public static HealthReading failed(Instant at, boolean reachable, int httpStatus, long responseMs, String error) {
        return new HealthReading(at, false, reachable, httpStatus, responseMs, error, Map.of(), null);
    }
}
