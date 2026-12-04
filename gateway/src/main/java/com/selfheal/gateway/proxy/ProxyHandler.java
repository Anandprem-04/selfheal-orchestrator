package com.selfheal.gateway.proxy;

import com.selfheal.gateway.GatewayConfig;
import com.selfheal.gateway.metrics.RequestMetrics;
import com.selfheal.gateway.resilience.CircuitBreakers;
import com.selfheal.gateway.routing.HealthyInstanceCache;
import com.selfheal.gateway.routing.Instance;
import com.selfheal.gateway.routing.InstanceSelector;
import com.selfheal.gateway.routing.RouteEntry;
import com.selfheal.gateway.security.ControlToken;
import com.selfheal.gateway.security.PublicPathBlocker;
import com.selfheal.gateway.security.RateLimiter;
import com.selfheal.gateway.util.Responses;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles every customer request on the public port. This is the gateway's main path:
 * <ol>
 *   <li>Rate limit per client IP ({@link RateLimiter}): 429 when exceeded.</li>
 *   <li>Refuse internal paths ({@link PublicPathBlocker}): 404.</li>
 *   <li>Match the path to a route ({@link HealthyInstanceCache}): 404 when none.</li>
 *   <li>Pick a healthy replica whose circuit is closed ({@link InstanceSelector}): 503 when none.</li>
 *   <li>Forward the request and stream the answer back.</li>
 *   <li>On a timeout or refused connection, retry once on another replica, for GET,
 *       HEAD and OPTIONS only. POST, PUT, PATCH and DELETE are never retried, so a
 *       payment is never sent twice by the gateway (edge case EC-21).</li>
 *   <li>Record the time and result for the replica ({@link RequestMetrics}) and its
 *       circuit breaker ({@link CircuitBreakers}).</li>
 * </ol>
 * The orchestrator takes no part in any of this.
 */
public final class ProxyHandler implements HttpHandler {

    private static final Logger LOG = Logger.getLogger(ProxyHandler.class.getName());

    /** Headers that describe one connection only and must not be passed on. */
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "proxy-connection",
            "te", "trailer", "transfer-encoding", "upgrade", "host", "content-length", "expect");

    /** Headers the gateway sets itself, or must never pass on to a service. */
    private static final Set<String> REPLACED = Set.of(
            "x-forwarded-for", "x-forwarded-proto", "x-forwarded-host",
            ControlToken.HEADER.toLowerCase(Locale.ROOT));

    private static final Set<String> RETRYABLE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final GatewayConfig config;
    private final HealthyInstanceCache cache;
    private final InstanceSelector selector;
    private final CircuitBreakers breakers;
    private final RequestMetrics metrics;
    private final PublicPathBlocker blocker;
    private final RateLimiter rateLimiter;
    private final LongSupplier clock;
    private final HttpClient client;

    public ProxyHandler(GatewayConfig config, HealthyInstanceCache cache, InstanceSelector selector,
                        CircuitBreakers breakers, RequestMetrics metrics, PublicPathBlocker blocker,
                        RateLimiter rateLimiter, LongSupplier clock) {
        this.config = config;
        this.cache = cache;
        this.selector = selector;
        this.breakers = breakers;
        this.metrics = metrics;
        this.blocker = blocker;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(config.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            proxy(exchange);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            safeError(exchange, 503, "gateway is shutting down");
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Unexpected error while handling " + exchange.getRequestURI(), e);
            safeError(exchange, 500, "gateway error");
        } finally {
            exchange.close();
        }
    }

    private void proxy(HttpExchange exchange) throws IOException, InterruptedException {
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        URI uri = exchange.getRequestURI();
        String clientIp = ClientAddress.of(exchange, config.trustForwardedFor());

        if (!rateLimiter.tryAcquire(clientIp)) {
            exchange.getResponseHeaders().set("Retry-After", "1");
            Responses.error(exchange, 429, "too many requests");
            return;
        }
        String decodedPath = uri.getPath() == null ? "/" : uri.getPath();
        if (blocker.isBlocked(decodedPath)) {
            Responses.error(exchange, 404, "not found");
            return;
        }
        Optional<RouteEntry> match = cache.match(decodedPath);
        if (match.isEmpty()) {
            Responses.error(exchange, 404, "no route for this path");
            return;
        }
        RouteEntry route = match.get();

        byte[] body = exchange.getRequestBody().readNBytes((int) Math.min(Integer.MAX_VALUE - 8, config.maxBodyBytes() + 1));
        if (body.length > config.maxBodyBytes()) {
            Responses.error(exchange, 413, "request body too large");
            return;
        }

        int maxAttempts = RETRYABLE_METHODS.contains(method) ? 2 : 1;
        Set<String> tried = new HashSet<>();
        int lastStatus = 503;
        String lastMessage = "no healthy replica for " + route.service();

        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            Optional<Instance> chosen = selector.select(route, tried);
            if (chosen.isEmpty()) {
                break;
            }
            Instance instance = chosen.get();
            tried.add(instance.id());
            HttpRequest request = buildRequest(exchange, method, uri, body, instance, clientIp);
            long started = clock.getAsLong();
            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                long elapsed = clock.getAsLong() - started;
                int status = response.statusCode();
                boolean serverError = status >= 500;
                metrics.record(instance.id(), route.service(), elapsed, serverError);
                if (serverError) {
                    breakers.recordFailure(instance.id());
                } else {
                    breakers.recordSuccess(instance.id());
                }
                boolean canRetry = status == 503 && attempt + 1 < maxAttempts && route.instances().size() > tried.size();
                if (canRetry) {
                    response.body().close();
                    lastStatus = 503;
                    lastMessage = "replica unavailable";
                    continue;
                }
                relay(exchange, method, response);
                return;
            } catch (HttpTimeoutException e) {
                recordFailure(instance, route, started);
                lastStatus = 504;
                lastMessage = "replica did not answer in time";
            } catch (IOException e) {
                recordFailure(instance, route, started);
                lastStatus = 502;
                lastMessage = "replica could not be reached";
            }
        }
        Responses.error(exchange, lastStatus, lastMessage);
    }

    private void recordFailure(Instance instance, RouteEntry route, long started) {
        metrics.record(instance.id(), route.service(), clock.getAsLong() - started, true);
        breakers.recordFailure(instance.id());
    }

    private HttpRequest buildRequest(HttpExchange exchange, String method, URI uri, byte[] body,
                                     Instance instance, String clientIp) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(instance.target(uri.getRawPath(), uri.getRawQuery()))
                .timeout(Duration.ofMillis(config.requestTimeoutMs()))
                .method(method, body.length == 0
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        Headers incoming = exchange.getRequestHeaders();
        for (Map.Entry<String, List<String>> header : incoming.entrySet()) {
            String name = header.getKey();
            String lower = name.toLowerCase(Locale.ROOT);
            if (HOP_BY_HOP.contains(lower) || REPLACED.contains(lower)) {
                continue;
            }
            for (String value : header.getValue()) {
                try {
                    builder.header(name, value);
                } catch (IllegalArgumentException restricted) {
                    // The JDK refuses a few headers (for example Date). They are not needed upstream.
                }
            }
        }
        String existing = incoming.getFirst("X-Forwarded-For");
        String forwardedFor = config.trustForwardedFor() && existing != null && !existing.isBlank()
                ? existing + ", " + clientIp : clientIp;
        builder.header("X-Forwarded-For", forwardedFor);
        builder.header("X-Forwarded-Proto", config.tlsEnabled() ? "https" : "http");
        String host = incoming.getFirst("Host");
        if (host != null) {
            builder.header("X-Forwarded-Host", host);
        }
        if (incoming.getFirst("X-Request-Id") == null) {
            builder.header("X-Request-Id", UUID.randomUUID().toString());
        }
        return builder.build();
    }

    private void relay(HttpExchange exchange, String method, HttpResponse<InputStream> response) throws IOException {
        Headers outgoing = exchange.getResponseHeaders();
        for (Map.Entry<String, List<String>> header : response.headers().map().entrySet()) {
            String lower = header.getKey().toLowerCase(Locale.ROOT);
            if (HOP_BY_HOP.contains(lower) || lower.startsWith(":")) {
                continue;
            }
            for (String value : header.getValue()) {
                outgoing.add(header.getKey(), value);
            }
        }
        int status = response.statusCode();
        long declared = response.headers().firstValueAsLong("content-length").orElse(-1L);
        boolean noBody = "HEAD".equals(method) || status == 204 || status == 304 || declared == 0;
        try (InputStream in = response.body()) {
            if (noBody) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            // 0 tells the JDK server to send the body in chunks when the length is unknown
            exchange.sendResponseHeaders(status, declared > 0 ? declared : 0);
            try (OutputStream out = exchange.getResponseBody()) {
                in.transferTo(out);
            }
        }
    }

    private static void safeError(HttpExchange exchange, int status, String message) {
        try {
            Responses.error(exchange, status, message);
        } catch (IOException | RuntimeException ignored) {
            // The answer was already partly sent; nothing more can be done for this request.
        }
    }
}
