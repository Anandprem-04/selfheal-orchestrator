package com.selfheal.gateway.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.selfheal.gateway.resilience.CircuitBreakers;
import com.selfheal.gateway.routing.HealthyInstanceCache;
import com.selfheal.gateway.routing.Instance;
import com.selfheal.gateway.routing.RouteEntry;
import com.selfheal.gateway.routing.RouteTable;
import com.selfheal.gateway.security.ControlToken;
import com.selfheal.gateway.util.Json;
import com.selfheal.gateway.util.Responses;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The control port, used only by the orchestrator and by Docker's health check.
 *
 * <table>
 *   <tr><th>Request</th><th>Token</th><th>Purpose</th></tr>
 *   <tr><td>GET /internal/health</td><td>no</td><td>Is the gateway itself running?</td></tr>
 *   <tr><td>POST /internal/instances</td><td>yes</td><td>Replace the list of healthy replicas</td></tr>
 *   <tr><td>GET /internal/routes</td><td>yes</td><td>Show the current list and circuit breakers</td></tr>
 * </table>
 *
 * The token is the {@code X-Control-Token} header. This port is never published to
 * the internet in docker-compose.yml.
 */
public final class ControlHandler implements HttpHandler {

    private static final Logger LOG = Logger.getLogger(ControlHandler.class.getName());
    private static final int MAX_UPDATE_BYTES = 1024 * 1024;

    private final HealthyInstanceCache cache;
    private final CircuitBreakers breakers;
    private final ControlToken token;

    public ControlHandler(HealthyInstanceCache cache, CircuitBreakers breakers, ControlToken token) {
        this.cache = cache;
        this.breakers = breakers;
        this.token = token;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("/internal/health".equals(path) && "GET".equals(method)) {
                health(exchange);
            } else if (!token.matches(exchange.getRequestHeaders().getFirst(ControlToken.HEADER))) {
                Responses.error(exchange, 401, "missing or wrong control token");
            } else if ("/internal/instances".equals(path) && "POST".equals(method)) {
                updateInstances(exchange);
            } else if ("/internal/routes".equals(path) && "GET".equals(method)) {
                showRoutes(exchange);
            } else {
                Responses.error(exchange, 404, "not found");
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Control request failed", e);
            Responses.error(exchange, 500, "control error");
        } finally {
            exchange.close();
        }
    }

    private void health(HttpExchange exchange) throws IOException {
        RouteTable table = cache.table();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("routes", table.routes().size());
        body.put("healthy_replicas", table.instanceCount());
        body.put("route_source", table.source());
        body.put("route_version", table.version());
        body.put("route_updated_at", table.updatedAt().toString());
        Responses.json(exchange, 200, body);
    }

    private void updateInstances(HttpExchange exchange) throws IOException {
        byte[] raw = exchange.getRequestBody().readNBytes(MAX_UPDATE_BYTES + 1);
        if (raw.length > MAX_UPDATE_BYTES) {
            Responses.error(exchange, 413, "update too large");
            return;
        }
        RouteTable table;
        try {
            table = parse(Json.MAPPER.readTree(raw));
        } catch (IOException | IllegalArgumentException e) {
            Responses.error(exchange, 400, "invalid update: " + e.getMessage());
            return;
        }
        boolean accepted = cache.replace(table);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accepted", accepted);
        body.put("version", cache.table().version());
        body.put("routes", table.routes().size());
        body.put("healthy_replicas", table.instanceCount());
        Responses.json(exchange, accepted ? 200 : 409, body);
    }

    private void showRoutes(HttpExchange exchange) throws IOException {
        RouteTable table = cache.table();
        List<Map<String, Object>> routes = new ArrayList<>();
        for (RouteEntry route : table.routes()) {
            List<Map<String, Object>> instances = new ArrayList<>();
            for (Instance instance : route.instances()) {
                instances.add(Map.of("id", instance.id(), "url", instance.baseUrl().toString()));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("service", route.service());
            item.put("prefix", route.prefix());
            item.put("instances", instances);
            routes.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", table.version());
        body.put("source", table.source());
        body.put("updated_at", table.updatedAt().toString());
        body.put("routes", routes);
        body.put("circuit_breakers", breakers.states());
        Responses.json(exchange, 200, body);
    }

    /**
     * Reads an update of this shape:
     * <pre>
     * { "version": 1733300000000,
     *   "routes": [ { "service": "catalogue", "prefix": "/api/catalogue",
     *                 "instances": [ { "id": "selfheal-catalogue-1", "url": "http://172.20.0.5:8000" } ] } ] }
     * </pre>
     */
    static RouteTable parse(JsonNode root) {
        if (root == null || !root.has("version") || !root.has("routes") || !root.get("routes").isArray()) {
            throw new IllegalArgumentException("expected {\"version\": number, \"routes\": [...]}");
        }
        long version = root.get("version").asLong();
        List<RouteEntry> routes = new ArrayList<>();
        for (JsonNode r : root.get("routes")) {
            String service = text(r, "service");
            String prefix = text(r, "prefix");
            if (prefix.equals("/internal") || prefix.startsWith("/internal/")) {
                throw new IllegalArgumentException("a route may not use /internal");
            }
            List<Instance> instances = new ArrayList<>();
            JsonNode list = r.get("instances");
            if (list != null && list.isArray()) {
                for (JsonNode i : list) {
                    instances.add(new Instance(text(i, "id"), service, URI.create(text(i, "url"))));
                }
            }
            routes.add(new RouteEntry(prefix, service, instances));
        }
        return new RouteTable(routes, version, Instant.now(), "orchestrator");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("missing text field '" + field + "'");
        }
        return value.asText();
    }
}
