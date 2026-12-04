package com.selfheal.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Starts a real gateway on free ports, with two small fake replicas behind it, and
 * sends real HTTP requests through it. No Docker and no orchestrator are needed.
 */
class GatewayIntegrationTest {

    private static final String TOKEN = "test-token-0123456789";

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<HttpServer> upstreams = new java.util.ArrayList<>();
    private final AtomicInteger postsSeen = new AtomicInteger();
    private Gateway gateway;

    @BeforeEach
    void start() throws Exception {
        Map<String, String> env = new HashMap<>();
        env.put("PUBLIC_PORT", "0");
        env.put("CONTROL_PORT", "0");
        env.put("CONTROL_TOKEN", TOKEN);
        env.put("RATE_LIMIT_PER_SECOND", "1000");
        env.put("RATE_LIMIT_BURST", "1000");
        env.put("REQUEST_TIMEOUT_MS", "1500");
        gateway = new Gateway(GatewayConfig.fromMap(env));
        gateway.start();
    }

    @AfterEach
    void stop() {
        gateway.stop(0);
        upstreams.forEach(s -> s.stop(0));
    }

    @Test
    void requestsReachHealthyReplicasInTurnWithForwardedHeaders() throws Exception {
        int a = fakeReplica("replica-a");
        int b = fakeReplica("replica-b");
        assertEquals(200, pushRoutes(1, "catalogue", "/api/catalogue", Map.of("cat-1", a, "cat-2", b)).statusCode());

        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            HttpResponse<String> response = get("/api/catalogue/products?page=1");
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("path=/api/catalogue/products?page=1"), response.body());
            assertTrue(response.body().contains("xff=127.0.0.1"), "X-Forwarded-For must be set: " + response.body());
            assertTrue(response.body().contains("token=null"), "control token must never reach a service");
            seen.add(response.body().substring(0, response.body().indexOf(' ')));
        }
        assertEquals(Set.of("replica-a", "replica-b"), seen);
    }

    @Test
    void getIsRetriedOnAnotherReplicaWhenOneIsDown() throws Exception {
        int alive = fakeReplica("alive");
        int dead = freePort();
        pushRoutes(2, "catalogue", "/api/catalogue", Map.of("cat-dead", dead, "cat-alive", alive));
        for (int i = 0; i < 6; i++) {
            HttpResponse<String> response = get("/api/catalogue/x");
            assertEquals(200, response.statusCode(), "GET must succeed through the retry");
            assertTrue(response.body().startsWith("alive"));
        }
    }

    @Test
    void postIsNeverRetried() throws Exception {
        int dead = freePort();
        pushRoutes(3, "payment", "/api/payment", Map.of("pay-dead", dead));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(publicUri("/api/payment/pay"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(502, response.statusCode());
        assertEquals(0, postsSeen.get());
    }

    @Test
    void postBodyIsForwardedOnce() throws Exception {
        int a = fakeReplica("replica-a");
        pushRoutes(4, "payment", "/api/payment", Map.of("pay-1", a));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(publicUri("/api/payment/pay"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":100}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("body={\"amount\":100}"), response.body());
        assertEquals(1, postsSeen.get());
    }

    @Test
    void routeWithNoHealthyReplicaAnswers503() throws Exception {
        pushRoutes(5, "orders", "/api/orders", Map.of());
        assertEquals(503, get("/api/orders/1").statusCode());
    }

    @Test
    void unknownAndBlockedPathsAnswer404() throws Exception {
        int a = fakeReplica("replica-a");
        pushRoutes(6, "catalogue", "/api/catalogue", Map.of("cat-1", a));
        assertEquals(404, get("/nothing-here").statusCode());
        assertEquals(404, get("/api/catalogue/health").statusCode());
        assertEquals(404, get("/internal/instances").statusCode());
    }

    @Test
    void controlPortNeedsTheToken() throws Exception {
        HttpResponse<String> noToken = http.send(HttpRequest.newBuilder(controlUri("/internal/instances"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"version\":1,\"routes\":[]}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, noToken.statusCode());
        HttpResponse<String> health = http.send(HttpRequest.newBuilder(controlUri("/internal/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("\"status\":\"UP\""));
    }

    @Test
    void metricsAreCountedPerReplica() throws Exception {
        int a = fakeReplica("replica-a");
        pushRoutes(7, "catalogue", "/api/catalogue", Map.of("cat-1", a));
        get("/api/catalogue/a");
        get("/api/catalogue/b");
        var snapshots = gateway.metrics().drain();
        assertEquals(1, snapshots.size());
        assertEquals(2, snapshots.get(0).requests());
        assertEquals(0, snapshots.get(0).errors());
        assertTrue(gateway.metrics().drain().isEmpty(), "drain starts a new window");
    }

    // ----------------------------------------------------------------- helpers

    private int fakeReplica(String name) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("POST".equals(exchange.getRequestMethod())) {
                postsSeen.incrementAndGet();
            }
            String reply = name + " path=" + exchange.getRequestURI()
                    + " xff=" + exchange.getRequestHeaders().getFirst("X-Forwarded-For")
                    + " token=" + exchange.getRequestHeaders().getFirst("X-Control-Token")
                    + " body=" + body;
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        upstreams.add(server);
        return server.getAddress().getPort();
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private HttpResponse<String> pushRoutes(long version, String service, String prefix, Map<String, Integer> replicas)
            throws Exception {
        StringBuilder instances = new StringBuilder();
        for (Map.Entry<String, Integer> r : replicas.entrySet()) {
            if (instances.length() > 0) {
                instances.append(',');
            }
            instances.append("{\"id\":\"").append(r.getKey()).append("\",\"url\":\"http://127.0.0.1:")
                    .append(r.getValue()).append("\"}");
        }
        String body = "{\"version\":" + version + ",\"routes\":[{\"service\":\"" + service + "\",\"prefix\":\""
                + prefix + "\",\"instances\":[" + instances + "]}]}";
        return http.send(HttpRequest.newBuilder(controlUri("/internal/instances"))
                .header("X-Control-Token", TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(publicUri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI publicUri(String path) {
        return URI.create("http://127.0.0.1:" + gateway.publicPort() + path);
    }

    private URI controlUri(String path) {
        return URI.create("http://127.0.0.1:" + gateway.controlPort() + path);
    }
}
