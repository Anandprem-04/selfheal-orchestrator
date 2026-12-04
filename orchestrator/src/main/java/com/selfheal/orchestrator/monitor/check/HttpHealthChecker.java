package com.selfheal.orchestrator.monitor.check;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.HealthReading;

import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Calls a replica's health URL (architecture Part 4.2).
 *
 * <p>Healthy only when the answer is 2xx, within the timeout (1 second by default),
 * without a redirect (EC-02). At most 4 KB of the answer is read (EC-06). When the
 * answer is JSON, the fields {@code status}, {@code version} and {@code checks} are
 * kept; everything else is ignored.
 */
public final class HttpHealthChecker implements HealthChecker {

    private final HttpClient client;
    private final Duration timeout;
    private final int maxBodyBytes;
    private final ObjectMapper mapper;
    private final Clock clock;

    public HttpHealthChecker(Duration timeout, int maxBodyBytes, ObjectMapper mapper, Clock clock) {
        this.timeout = timeout;
        this.maxBodyBytes = maxBodyBytes;
        this.mapper = mapper;
        this.clock = clock;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public CheckType type() {
        return CheckType.HTTP;
    }

    @Override
    public HealthReading check(CheckTarget target) {
        long started = System.nanoTime();
        if (target.ip() == null || target.port() == null) {
            return HealthReading.failed(clock.instant(), false, 0, 0, "no address known for this replica");
        }
        String path = target.path() == null || target.path().isBlank() ? "/health" : target.path();
        URI uri = URI.create("http://" + target.ip() + ":" + target.port() + path);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", "selfheal-orchestrator")
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] body;
            try (InputStream in = response.body()) {
                body = in.readNBytes(maxBodyBytes);
            }
            long elapsed = elapsedMs(started);
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                return HealthReading.failed(clock.instant(), true, status, elapsed,
                        "health URL redirects (HTTP " + status + "); it must answer directly");
            }
            if (status < 200 || status >= 300) {
                return HealthReading.failed(clock.instant(), true, status, elapsed, "health URL answered HTTP " + status);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            String version = null;
            try {
                JsonNode json = body.length == 0 ? null : mapper.readTree(body);
                if (json != null && json.isObject()) {
                    if (json.has("status")) {
                        data.put("status", json.get("status").asText());
                    }
                    if (json.has("version")) {
                        version = json.get("version").asText();
                        data.put("version", version);
                    }
                    if (json.has("checks") && json.get("checks").isObject()) {
                        data.put("checks", mapper.convertValue(json.get("checks"), Map.class));
                    }
                }
            } catch (Exception notJson) {
                // A plain-text answer is fine; only the status code matters
            }
            return HealthReading.passed(clock.instant(), status, elapsed, data, version);
        } catch (HttpConnectTimeoutException e) {
            return HealthReading.failed(clock.instant(), false, 0, elapsedMs(started), "could not connect within " + timeout.toMillis() + " ms");
        } catch (HttpTimeoutException e) {
            return HealthReading.failed(clock.instant(), false, 0, elapsedMs(started), "no answer within " + timeout.toMillis() + " ms");
        } catch (ConnectException e) {
            return HealthReading.failed(clock.instant(), false, 0, elapsedMs(started),
                    "connection refused on port " + target.port() + " (is the service listening on 0.0.0.0?)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return HealthReading.failed(clock.instant(), false, 0, elapsedMs(started), "check interrupted");
        } catch (Exception e) {
            return HealthReading.failed(clock.instant(), false, 0, elapsedMs(started),
                    "health check failed: " + e.getClass().getSimpleName());
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
