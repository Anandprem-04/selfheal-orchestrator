package com.selfheal.gateway.routing;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a fixed route table from the {@code STATIC_ROUTES} setting.
 *
 * <p>Used only when the gateway runs without an orchestrator, for example in a
 * quick local test. Format, routes separated by {@code ;}:
 * <pre>
 *   service=prefix=http://host:port[,http://host:port...]
 *   catalogue=/api/catalogue=http://localhost:8000;orders=/api/orders=http://localhost:8001
 * </pre>
 * A table sent by the orchestrator always replaces the static one.
 */
public final class StaticRoutes {

    private StaticRoutes() {
    }

    public static RouteTable parse(String spec) {
        if (spec == null || spec.isBlank()) {
            return RouteTable.empty();
        }
        Map<String, RouteEntry> byPrefix = new LinkedHashMap<>();
        for (String part : spec.split(";")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            String[] fields = item.split("=", 3);
            if (fields.length != 3) {
                throw new IllegalArgumentException("STATIC_ROUTES entry must be service=prefix=urls, got: " + item);
            }
            String service = fields[0].trim();
            List<Instance> instances = new ArrayList<>();
            String[] urls = fields[2].split(",");
            for (int i = 0; i < urls.length; i++) {
                instances.add(new Instance(service + "-static-" + (i + 1), service, URI.create(urls[i].trim())));
            }
            RouteEntry entry = new RouteEntry(fields[1].trim(), service, instances);
            byPrefix.put(entry.prefix(), entry);
        }
        return new RouteTable(new ArrayList<>(byPrefix.values()), 0, Instant.now(), "static");
    }
}
