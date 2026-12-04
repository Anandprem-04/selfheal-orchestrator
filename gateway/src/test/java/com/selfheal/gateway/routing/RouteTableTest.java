package com.selfheal.gateway.routing;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteTableTest {

    private static RouteEntry route(String prefix, String service) {
        return new RouteEntry(prefix, service, List.of(new Instance(service + "-1", service, URI.create("http://10.0.0.1:8000"))));
    }

    @Test
    void longestPrefixWins() {
        RouteTable table = new RouteTable(List.of(route("/api/orders", "orders"), route("/api/orders/admin", "admin")),
                1, Instant.now(), "orchestrator");
        assertEquals("admin", table.match("/api/orders/admin/list").orElseThrow().service());
        assertEquals("orders", table.match("/api/orders/42").orElseThrow().service());
    }

    @Test
    void prefixMustMatchWholeSegment() {
        RouteTable table = new RouteTable(List.of(route("/api/catalogue", "catalogue")), 1, Instant.now(), "orchestrator");
        assertTrue(table.match("/api/catalogue").isPresent());
        assertTrue(table.match("/api/catalogue/products").isPresent());
        assertFalse(table.match("/api/cataloguex").isPresent(), "a longer word must not match");
        assertFalse(table.match("/other").isPresent());
    }

    @Test
    void trailingSlashIsIgnoredInPrefix() {
        assertEquals("/api/catalogue", route("/api/catalogue/", "catalogue").prefix());
    }

    @Test
    void duplicatePrefixesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new RouteTable(
                List.of(route("/api/a", "a"), route("/api/a", "b")), 1, Instant.now(), "orchestrator"));
    }

    @Test
    void unsafePrefixesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> route("api/no-slash", "x"));
        assertThrows(IllegalArgumentException.class, () -> route("/api/../x", "x"));
    }

    @Test
    void instanceUrlMustBePlainHostAndPort() {
        assertThrows(IllegalArgumentException.class, () -> new Instance("a", "s", URI.create("https://10.0.0.1:8000")));
        assertThrows(IllegalArgumentException.class, () -> new Instance("a", "s", URI.create("http://10.0.0.1")));
        assertThrows(IllegalArgumentException.class, () -> new Instance("a", "s", URI.create("http://10.0.0.1:80/x")));
        Instance ok = new Instance("a", "s", URI.create("http://10.0.0.1:8000"));
        assertEquals("http://10.0.0.1:8000/api/x?q=1%202", ok.target("/api/x", "q=1%202").toString());
    }

    @Test
    void staticRoutesAreParsed() {
        RouteTable table = StaticRoutes.parse("catalogue=/api/catalogue=http://localhost:8000,http://localhost:8001;orders=/api/orders=http://localhost:8002");
        assertEquals(2, table.routes().size());
        assertEquals(3, table.instanceCount());
        assertEquals("static", table.source());
    }

    @Test
    void cacheIgnoresOlderOrchestratorVersions() {
        HealthyInstanceCache cache = new HealthyInstanceCache();
        assertTrue(cache.replace(new RouteTable(List.of(route("/a", "a")), 10, Instant.now(), "orchestrator")));
        assertFalse(cache.replace(new RouteTable(List.of(route("/b", "b")), 9, Instant.now(), "orchestrator")));
        assertEquals("a", cache.match("/a").orElseThrow().service());
    }
}
