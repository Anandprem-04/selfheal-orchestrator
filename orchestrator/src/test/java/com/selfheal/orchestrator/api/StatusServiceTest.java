package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ServiceState;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** How a service's state follows from its replicas (architecture Part 2.3). */
class StatusServiceTest {

    private ServiceState stateWith(ReplicaState first, ReplicaState second, boolean warming) {
        ServiceRegistry registry = Fixtures.registry();
        registry.upsert(Fixtures.container("a", "s", 1, "running", 0, Fixtures.labels("s", "/api/s", "3"), "172.20.0.5"),
                Fixtures.T0).replica().moveTo(first, "t", Fixtures.T0);
        registry.upsert(Fixtures.container("b", "s", 2, "running", 0, Fixtures.labels("s", "/api/s", "3"), "172.20.0.6"),
                Fixtures.T0).replica().moveTo(second, "t", Fixtures.T0);
        return StatusService.serviceState(registry.snapshot("s").orElseThrow(), warming);
    }

    @Test
    void serviceStates() {
        assertEquals(ServiceState.HEALTHY, stateWith(ReplicaState.HEALTHY, ReplicaState.HEALTHY, false));
        assertEquals(ServiceState.DEGRADED, stateWith(ReplicaState.HEALTHY, ReplicaState.FAILED, false));
        assertEquals(ServiceState.DOWN, stateWith(ReplicaState.FAILED, ReplicaState.NEEDS_ATTENTION, false));
        assertEquals(ServiceState.STARTING, stateWith(ReplicaState.STARTING, ReplicaState.FAILED, false));
        assertEquals(ServiceState.HEALTHY, stateWith(ReplicaState.HEALTHY, ReplicaState.STOPPED_BY_OPERATOR, false),
                "a replica stopped on purpose does not count");
        assertEquals(ServiceState.UNKNOWN, stateWith(ReplicaState.HEALTHY, ReplicaState.HEALTHY, true));
    }
}
