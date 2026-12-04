package com.selfheal.gateway.routing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * An unchangeable snapshot of every route. A new table replaces the old one in a
 * single step, so a request never sees half of an update.
 *
 * <p>Routes are kept longest prefix first, so {@code /api/orders/admin} would win over
 * {@code /api/orders} if both existed.
 */
public final class RouteTable {

    private static final RouteTable EMPTY = new RouteTable(List.of(), 0, Instant.EPOCH, "none");

    private final List<RouteEntry> routes;
    private final long version;
    private final Instant updatedAt;
    private final String source;

    public RouteTable(List<RouteEntry> routes, long version, Instant updatedAt, String source) {
        List<RouteEntry> sorted = new ArrayList<>(routes);
        sorted.sort(Comparator.comparingInt((RouteEntry r) -> r.prefix().length()).reversed());
        Set<String> seen = new HashSet<>();
        for (RouteEntry route : sorted) {
            if (!seen.add(route.prefix())) {
                throw new IllegalArgumentException("Two routes use the same prefix: " + route.prefix());
            }
        }
        this.routes = List.copyOf(sorted);
        this.version = version;
        this.updatedAt = updatedAt;
        this.source = source;
    }

    public static RouteTable empty() {
        return EMPTY;
    }

    /** The route for a request path, or empty when no route matches. */
    public Optional<RouteEntry> match(String path) {
        for (RouteEntry route : routes) {
            if (route.matches(path)) {
                return Optional.of(route);
            }
        }
        return Optional.empty();
    }

    public List<RouteEntry> routes() {
        return routes;
    }

    public long version() {
        return version;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    /** Where the table came from: "orchestrator", "static" or "none". */
    public String source() {
        return source;
    }

    public int instanceCount() {
        int count = 0;
        for (RouteEntry route : routes) {
            count += route.instances().size();
        }
        return count;
    }
}
