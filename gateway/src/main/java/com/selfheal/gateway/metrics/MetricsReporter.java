package com.selfheal.gateway.metrics;

import com.selfheal.gateway.security.ControlToken;
import com.selfheal.gateway.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Sends the per-replica figures to the orchestrator every few seconds
 * ({@code POST /internal/metrics}).
 *
 * <p>The orchestrator uses them to spot replicas that answer health checks but fail
 * real customer requests or answer too slowly (the {@code degraded} state).
 * If the orchestrator is down, the figures of that window are dropped; customers are
 * not affected.
 */
public final class MetricsReporter implements Runnable {

    private static final Logger LOG = Logger.getLogger(MetricsReporter.class.getName());

    private final RequestMetrics metrics;
    private final URI target;
    private final ControlToken token;
    private final long windowMillis;
    private final HttpClient client;
    private volatile long lastFailureLog;

    public MetricsReporter(RequestMetrics metrics, String targetUrl, ControlToken token, long windowMillis) {
        this.metrics = metrics;
        this.target = URI.create(targetUrl);
        this.token = token;
        this.windowMillis = windowMillis;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public void run() {
        try {
            List<RequestMetrics.Snapshot> snapshots = metrics.drain();
            List<Map<String, Object>> instances = new ArrayList<>();
            for (RequestMetrics.Snapshot s : snapshots) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.id());
                item.put("service", s.service());
                item.put("requests", s.requests());
                item.put("errors", s.errors());
                item.put("total_ms", s.totalMillis());
                item.put("max_ms", s.maxMillis());
                instances.add(item);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("window_ms", windowMillis);
            body.put("sent_at", System.currentTimeMillis());
            body.put("instances", instances);
            HttpRequest request = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .header(ControlToken.HEADER, token.value())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(Json.MAPPER.writeValueAsBytes(body)))
                    .build();
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 300) {
                logFailure("orchestrator answered HTTP " + response.statusCode(), null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logFailure("orchestrator not reachable: " + e.getClass().getSimpleName(), e);
        }
    }

    /** Logs at most one warning a minute, so a long orchestrator outage does not flood the log. */
    private void logFailure(String message, Exception e) {
        long now = System.currentTimeMillis();
        if (now - lastFailureLog > 60_000) {
            lastFailureLog = now;
            LOG.log(Level.WARNING, "Metrics not delivered (" + message + "). Customer traffic is not affected.");
        } else if (e != null) {
            LOG.log(Level.FINE, "Metrics not delivered", e);
        }
    }
}
