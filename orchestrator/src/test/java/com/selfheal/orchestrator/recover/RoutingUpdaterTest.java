package com.selfheal.orchestrator.recover;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which replicas go into the gateway's list (rule 3 of the design). */
class RoutingUpdaterTest {

    private final ServiceRegistry registry = Fixtures.registry();
    private final RoutingUpdater routing = new RoutingUpdater(registry, "http://gateway:8081", "token-0123456789abcdef",
            new ObjectMapper());

    private Replica add(String id, String service, int n, String route, String ip, ReplicaState state) {
        Replica r = registry.upsert(Fixtures.container(id, service, n, "running", 0,
                Fixtures.labels(service, route, "3"), ip), Fixtures.T0).replica();
        r.moveTo(state, "test", Fixtures.T0);
        return r;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> routes() {
        return (List<Map<String, Object>>) routing.buildUpdate().get("routes");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> instances(Map<String, Object> route) {
        return (List<Map<String, Object>>) route.get("instances");
    }

    @Test
    void onlyHealthyReplicasAreListed() {
        add("c1", "catalogue", 1, "/api/catalogue", "172.20.0.5", ReplicaState.HEALTHY);
        add("c2", "catalogue", 2, "/api/catalogue", "172.20.0.6", ReplicaState.FAILED);
        List<Map<String, Object>> routes = routes();
        assertEquals(1, routes.size());
        assertEquals("/api/catalogue", routes.get(0).get("prefix"));
        assertEquals(1, instances(routes.get(0)).size());
        assertEquals("http://172.20.0.5:8000", instances(routes.get(0)).get(0).get("url"));
    }

    @Test
    void degradedAreUsedOnlyWhenNothingIsHealthy() {
        add("c1", "catalogue", 1, "/api/catalogue", "172.20.0.5", ReplicaState.DEGRADED);
        add("c2", "catalogue", 2, "/api/catalogue", "172.20.0.6", ReplicaState.RECOVERING);
        assertEquals(1, instances(routes().get(0)).size());
        assertEquals("selfheal-catalogue-1", instances(routes().get(0)).get(0).get("id"));
    }

    @Test
    void servicesWithoutRouteAreNotListedAndClashesKeepTheFirst() {
        add("w1", "worker", 1, null, "172.20.0.9", ReplicaState.HEALTHY);
        add("a1", "alpha", 1, "/api/same", "172.20.0.7", ReplicaState.HEALTHY);
        add("b1", "beta", 1, "/api/same", "172.20.0.8", ReplicaState.HEALTHY);
        List<Map<String, Object>> routes = routes();
        assertEquals(1, routes.size());
        assertEquals("alpha", routes.get(0).get("service"));
    }

    @Test
    void versionsAlwaysIncrease() {
        long first = (Long) routing.buildUpdate().get("version");
        long second = (Long) routing.buildUpdate().get("version");
        assertTrue(second > first);
    }
}
