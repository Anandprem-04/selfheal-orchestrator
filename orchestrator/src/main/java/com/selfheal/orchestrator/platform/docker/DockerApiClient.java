package com.selfheal.orchestrator.platform.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.selfheal.orchestrator.platform.PlatformException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * A small client for the Docker Engine HTTP API, reached through the socket proxy.
 *
 * <p>Only plain HTTP calls are made; there is no Docker library. This keeps the
 * commands the orchestrator can send easy to read and to audit: every one of them is
 * in {@link DockerAdapter}. The socket proxy refuses anything outside its allow-list
 * anyway (security risk SEC-01).
 */
public class DockerApiClient {

    private final String base;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final Duration timeout;

    /**
     * @param url        the socket proxy, for example http://socket-proxy:2375
     * @param apiVersion for example v1.41; becomes the first part of every path
     */
    public DockerApiClient(String url, String apiVersion, ObjectMapper mapper) {
        String trimmed = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.base = trimmed + "/" + apiVersion;
        this.mapper = mapper;
        this.timeout = Duration.ofSeconds(30);
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    /** GET returning JSON. Throws {@link PlatformException} with status 404 when the object does not exist. */
    public JsonNode get(String path) {
        HttpResponse<byte[]> response = send(HttpRequest.newBuilder(uri(path)).timeout(timeout).GET().build());
        return parse(response);
    }

    /** GET returning raw bytes, used for container logs. */
    public byte[] getBytes(String path) {
        HttpResponse<byte[]> response = send(HttpRequest.newBuilder(uri(path)).timeout(timeout).GET().build());
        check(response);
        return response.body();
    }

    /** POST with an optional JSON body. 304 (already in that state) counts as success. */
    public JsonNode post(String path, Object body) {
        HttpRequest.BodyPublisher publisher;
        try {
            publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body));
        } catch (IOException e) {
            throw new PlatformException("Could not write request body for " + path, e);
        }
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(publisher)
                .build();
        return parse(send(request));
    }

    public void delete(String path) {
        check(send(HttpRequest.newBuilder(uri(path)).timeout(timeout).DELETE().build()));
    }

    /**
     * Reads a stream of JSON lines (the events endpoint) and hands each to {@code sink}.
     * Returns when the stream ends or {@code keepRunning} turns false.
     */
    public void stream(String path, Consumer<JsonNode> sink, BooleanSupplier keepRunning) {
        HttpRequest request = HttpRequest.newBuilder(uri(path)).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new PlatformException("Docker event stream not reachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (response.statusCode() >= 300) {
            throw new PlatformException("Docker event stream refused: HTTP " + response.statusCode(), response.statusCode(), null);
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while (keepRunning.getAsBoolean() && (line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    sink.accept(mapper.readTree(line));
                }
            }
        } catch (IOException e) {
            throw new PlatformException("Docker event stream broke: " + e.getMessage(), e);
        }
    }

    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private URI uri(String path) {
        return URI.create(base + path);
    }

    private HttpResponse<byte[]> send(HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new PlatformException("Docker not reachable through the socket proxy (" + request.uri().getPath()
                    + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PlatformException("Interrupted while calling Docker", e);
        }
    }

    private JsonNode parse(HttpResponse<byte[]> response) {
        check(response);
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            return MissingNode.getInstance();
        }
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new PlatformException("Docker answered with something that is not JSON", e);
        }
    }

    private void check(HttpResponse<byte[]> response) {
        int status = response.statusCode();
        if (status < 300 || status == 304) {
            return;
        }
        String message = new String(response.body() == null ? new byte[0] : response.body(), StandardCharsets.UTF_8);
        try {
            JsonNode node = mapper.readTree(message);
            if (node != null && node.has("message")) {
                message = node.get("message").asText();
            }
        } catch (IOException ignored) {
            // keep the raw text
        }
        throw new PlatformException("Docker refused " + response.request().method() + " "
                + response.request().uri().getPath() + ": HTTP " + status + " " + message, status, null);
    }
}
