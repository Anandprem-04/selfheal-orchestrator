package com.selfheal.orchestrator.discovery;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Label reading and validation (architecture Part 4.1, edge case EC-22). */
class LabelsTest {

    private final LabelReader reader = new LabelReader(30);
    private final LabelValidator validator = new LabelValidator();

    @Test
    void defaultsAreFilledIn() {
        Map<String, String> labels = Map.of("selfheal.enabled", "true");
        ServiceSpec spec = reader.read("api", labels, Set.of(3000));
        assertEquals(3, spec.weight());
        assertEquals(CheckType.HTTP, spec.check());
        assertEquals("/health", spec.healthPath());
        assertEquals(3000, (int) spec.healthPort(), "the only exposed port is used");
        assertNull(spec.route());
        assertEquals(30, spec.startupGraceSeconds());
        assertFalse(spec.stateful());
        assertTrue(validator.validate(labels, Set.of(3000), 1).isEmpty());
    }

    @Test
    void everyLabelIsRead() {
        Map<String, String> labels = new HashMap<>(Fixtures.labels("payment", "/api/payments/", "5"));
        labels.put("selfheal.stateful", "true");
        labels.put("selfheal.latency.limit", "500");
        ServiceSpec spec = reader.read("payment", labels, Set.of());
        assertEquals(5, spec.weight());
        assertEquals("/api/payments", spec.route(), "trailing slash removed");
        assertEquals(8000, (int) spec.healthPort());
        assertEquals(500, spec.latencyLimitMs());
        assertTrue(spec.stateful());
    }

    @Test
    void wrongValuesAreReported() {
        Map<String, String> labels = new HashMap<>();
        labels.put("selfheal.enabled", "yes");
        labels.put("selfheal.weight", "9");
        labels.put("selfheal.check", "ping");
        labels.put("selfheal.health.path", "health");
        labels.put("selfheal.route", "/internal/x");
        labels.put("selfheal.schema", "2");
        labels.put("selfheal.startup.grace", "abc");
        labels.put("selfheal.helth.port", "80");
        List<String> errors = validator.validate(labels, Set.of(80, 443), 1);
        assertEquals(9, errors.size(), errors.toString());
    }

    @Test
    void scaleMaxBelowReplicaCountIsAnError() {
        Map<String, String> labels = new HashMap<>(Fixtures.labels("a", null, "3"));
        labels.put("selfheal.scale.max", "1");
        assertEquals(1, validator.validate(labels, Set.of(8000), 2).size());
    }

    @Test
    void workersNeedNoPort() {
        Map<String, String> labels = Map.of("selfheal.enabled", "true", "selfheal.check", "process");
        assertTrue(validator.validate(labels, Set.of(), 1).isEmpty());
    }

    @Test
    void registryKeepsOnlyOwnEnabledContainers() {
        ServiceRegistry registry = Fixtures.registry();
        assertTrue(registry.accepts(Fixtures.container("a1", "catalogue", 1, "running", 0,
                Fixtures.labels("catalogue", "/api/catalogue", "3"), "172.20.0.5")));
        Map<String, String> other = new HashMap<>(Fixtures.labels("x", null, "3"));
        other.put("com.docker.compose.project", "someone-else");
        assertFalse(registry.accepts(Fixtures.container("b1", "x", 1, "running", 0, other, "172.20.0.6")), "EC-28");
        assertTrue(ServiceRegistry.isReplaceLeftover("selfheal-payment-1-old-1764792012"));
        assertFalse(ServiceRegistry.isReplaceLeftover("selfheal-payment-1"));
    }
}
