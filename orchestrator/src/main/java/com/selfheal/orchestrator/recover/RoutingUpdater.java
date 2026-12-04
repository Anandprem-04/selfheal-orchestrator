package com.selfheal.orchestrator.recover;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ServiceGroup;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Sends the list of healthy replicas to the gateway ({@code POST /internal/instances}).
 *
 * <p>Rule 3 of the design: a broken replica leaves this list before it is repaired, so
 * customers move to healthy replicas first. Which replicas are listed:
 * <ul>
 *   <li>Every {@code healthy} replica of each service that has a {@code selfheal.route}.</li>
 *   <li>If a service has no healthy replica at all, its {@code degraded} ones, because a
 *       slow answer is better than none.</li>
 *   <li>When two services claim the same route, the first by name keeps it; pre-flight
 *       reports the clash (EC-27).</li>
 * </ul>
 * The list is sent shortly after any change ({@link #markChanged()}), and in full every
 * 5 seconds anyway, which corrects any difference after a gateway restart. Nothing is
 * sent during the orchestrator's warm-up, so a fresh orchestrator with no readings
 * yet never empties the gateway's list (BP-03).
 */
public final class RoutingUpdater {

    private static final Logger LOG = Logger.getLogger(RoutingUpdater.class.getName());

    private final ServiceRegistry registry;
    private final URI target;
    private final String token;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final AtomicBoolean changed = new AtomicBoolean(true);
    private final AtomicBoolean enabled = new AtomicBoolean(false);
    private final AtomicLong lastVersion = new AtomicLong();
    private volatile boolean inSync;
    private volatile long lastFailureLog;

    public RoutingUpdater(ServiceRegistry registry, String gatewayControlUrl, String token, ObjectMapper mapper) {
        this.registry = registry;
        String base = gatewayControlUrl.endsWith("/") ? gatewayControlUrl.substring(0, gatewayControlUrl.length() - 1) : gatewayControlUrl;
        this.target = URI.create(base + "/internal/instances");
        this.token = token;
        this.mapper = mapper;
        this.client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1)).build();
    }

    /** Called after the warm-up; before that nothing is sent. */
    public void enable() {
        enabled.set(true);
        changed.set(true);
    }

    public void markChanged() {
        changed.set(true);
    }

    /** True when the last send was accepted by the gateway. */
    public boolean inSync() {
        return inSync;
    }

    /** Sends the list if something changed since the last send. Called every 250 ms. */
    public void sendIfChanged() {
        if (enabled.get() && changed.getAndSet(false)) {
            if (!send()) {
                changed.set(true);
            }
        }
    }

    /** Sends the full list whatever happened. Called every 5 seconds. */
    public void sendFull() {
        if (enabled.get()) {
            changed.set(false);
            if (!send()) {
                changed.set(true);
            }
        }
    }

    /** Builds the update; public so the tests and the status page can see exactly what is sent. */
    public Map<String, Object> buildUpdate() {
        long version = lastVersion.updateAndGet(previous -> Math.max(previous + 1, System.currentTimeMillis()));
        List<Map<String, Object>> routes = new ArrayList<>();
        Set<String> usedPrefixes = new HashSet<>();
        synchronized (registry.lock()) {
            for (ServiceGroup group : registry.groups()) {
                if (group.spec() == null || !group.spec().hasRoute() || group.spec().healthPort() == null) {
                    continue;
                }
                if (!usedPrefixes.add(group.spec().route())) {
                    continue;
                }
                List<Map<String, Object>> instances = instancesIn(group, ReplicaState.HEALTHY);
                if (instances.isEmpty()) {
                    instances = instancesIn(group, ReplicaState.DEGRADED);
                }
                Map<String, Object> route = new LinkedHashMap<>();
                route.put("service", group.name());
                route.put("prefix", group.spec().route());
                route.put("instances", instances);
                routes.add(route);
            }
        }
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("version", version);
        update.put("routes", routes);
        return update;
    }

    private List<Map<String, Object>> instancesIn(ServiceGroup group, ReplicaState state) {
        List<Map<String, Object>> instances = new ArrayList<>();
        for (Replica replica : group.replicaList()) {
            if (replica.state() == state && replica.ip() != null && !replica.ip().isEmpty() && replica.running()) {
                Map<String, Object> instance = new LinkedHashMap<>();
                instance.put("id", replica.slot());
                instance.put("url", "http://" + replica.ip() + ":" + group.spec().healthPort());
                instances.add(instance);
            }
        }
        return instances;
    }

    private boolean send() {
        try {
            byte[] body = mapper.writeValueAsBytes(buildUpdate());
            HttpRequest request = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .header("X-Control-Token", token)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            inSync = response.statusCode() == 200;
            if (!inSync) {
                logFailure("gateway answered HTTP " + response.statusCode() + ": " + response.body());
            }
            return inSync;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            inSync = false;
            logFailure("gateway not reachable (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private void logFailure(String message) {
        long now = System.currentTimeMillis();
        if (now - lastFailureLog > 60_000) {
            lastFailureLog = now;
            LOG.warning("Routing list not delivered: " + message + ". The gateway keeps its last list and its own circuit breakers.");
        }
    }
}
