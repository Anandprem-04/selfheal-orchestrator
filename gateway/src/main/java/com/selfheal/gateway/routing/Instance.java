package com.selfheal.gateway.routing;

import java.net.URI;
import java.util.Objects;

/**
 * One replica that may receive traffic.
 *
 * @param id      the replica's name, for example {@code selfheal-catalogue-1}; used for
 *                circuit breakers and metrics
 * @param service the compose service name, for example {@code catalogue}
 * @param baseUrl where the replica listens on the private network, for example
 *                {@code http://172.20.0.5:8000}
 */
public record Instance(String id, String service, URI baseUrl) {

    public Instance {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (!"http".equals(baseUrl.getScheme()) || baseUrl.getHost() == null || baseUrl.getPort() <= 0) {
            throw new IllegalArgumentException("Instance URL must look like http://host:port, got: " + baseUrl);
        }
        if (baseUrl.getRawPath() != null && !baseUrl.getRawPath().isEmpty() && !"/".equals(baseUrl.getRawPath())) {
            throw new IllegalArgumentException("Instance URL must not contain a path, got: " + baseUrl);
        }
    }

    /** Builds the address for one request: the replica's host and port plus the original path and query. */
    public URI target(String rawPath, String rawQuery) {
        String path = rawPath == null || rawPath.isEmpty() ? "/" : rawPath;
        String query = rawQuery == null || rawQuery.isEmpty() ? "" : "?" + rawQuery;
        return URI.create("http://" + baseUrl.getHost() + ":" + baseUrl.getPort() + path + query);
    }
}
