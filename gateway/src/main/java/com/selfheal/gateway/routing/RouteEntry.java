package com.selfheal.gateway.routing;

import java.util.List;
import java.util.Objects;

/**
 * One public path and the healthy replicas that serve it.
 *
 * <p>The path is forwarded unchanged: a request for {@code /api/catalogue/products}
 * reaches the replica as {@code /api/catalogue/products}.
 *
 * @param prefix    the public path, for example {@code /api/catalogue}
 * @param service   the compose service behind it
 * @param instances the healthy replicas, possibly empty when none is healthy
 */
public record RouteEntry(String prefix, String service, List<Instance> instances) {

    public RouteEntry {
        Objects.requireNonNull(service, "service");
        prefix = normalisePrefix(prefix);
        instances = List.copyOf(instances);
    }

    /** True when this route serves the given request path. */
    public boolean matches(String path) {
        if ("/".equals(prefix)) {
            return true;
        }
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    static String normalisePrefix(String prefix) {
        if (prefix == null || prefix.isBlank() || !prefix.startsWith("/")) {
            throw new IllegalArgumentException("Route prefix must start with '/', got: " + prefix);
        }
        String p = prefix.trim();
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if (p.contains("..") || p.contains("//") || p.contains("*")) {
            throw new IllegalArgumentException("Route prefix must be a plain path, got: " + prefix);
        }
        return p;
    }
}
