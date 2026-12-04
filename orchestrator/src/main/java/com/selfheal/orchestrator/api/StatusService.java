package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.api.dto.ReplicaStatus;
import com.selfheal.orchestrator.api.dto.ServiceStatus;
import com.selfheal.orchestrator.api.dto.SystemHealth;
import com.selfheal.orchestrator.core.Engine;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceState;
import com.selfheal.orchestrator.model.ServiceView;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Builds the status API's answers from the orchestrator's latest readings.
 *
 * <p>The GET answers never call a replica: they read the registry, so they come back in
 * milliseconds and cannot fail because a replica is slow (architecture Part 2.3).
 */
public final class StatusService {

    private final Engine engine;
    private final Clock clock;

    public StatusService(Engine engine, Clock clock) {
        this.engine = engine;
        this.clock = clock;
    }

    public SystemHealth health() {
        List<ServiceView> services = engine.registry().snapshot();
        boolean warming = engine.warmingUp();
        int replicas = 0;
        int healthy = 0;
        Map<String, Integer> byState = new TreeMap<>();
        for (ServiceView s : services) {
            replicas += s.replicas().size();
            for (ReplicaView r : s.replicas()) {
                if (r.state() == ReplicaState.HEALTHY) {
                    healthy++;
                }
            }
            byState.merge(serviceState(s, warming).label(), 1, Integer::sum);
        }
        boolean brake = engine.sharedBrake().engaged();
        String status = warming ? "warming-up"
                : (!engine.dockerReachable() || brake || byState.containsKey("down")) ? "attention" : "ok";
        return new SystemHealth(status, clock.instant(), engine.startedAt(), warming, engine.dockerReachable(),
                engine.gatewayInSync(), engine.recordsAvailable(),
                new SystemHealth.Brake(brake, engine.sharedBrake().engagedAt(), engine.sharedBrake().reason()),
                services.size(), replicas, healthy, byState);
    }

    public List<ServiceStatus> services() {
        boolean warming = engine.warmingUp();
        List<ServiceStatus> result = new ArrayList<>();
        for (ServiceView s : engine.registry().snapshot()) {
            result.add(toStatus(s, warming, null));
        }
        return result;
    }

    public Optional<ServiceStatus> service(String name) {
        return engine.registry().snapshot(name).map(s -> toStatus(s, engine.warmingUp(), null));
    }

    public Optional<ReplicaStatus> replica(String service, String slot) {
        return engine.registry().snapshot(service).flatMap(s -> s.replicas().stream()
                .filter(r -> r.slot().equals(slot)).findFirst()).map(r -> toReplica(r, null));
    }

    /** Checks every replica of the service now and returns the fresh results (Idea B of Part 2.1). */
    public Optional<ServiceStatus> checkNow(String name) {
        if (engine.registry().snapshot(name).isEmpty()) {
            return Optional.empty();
        }
        Map<String, HealthReading> fresh = engine.checkNow(name);
        return engine.registry().snapshot(name).map(s -> toStatus(s, engine.warmingUp(), fresh));
    }

    /** Works out the state of a service from its replicas (table in Part 2.3). */
    public static ServiceState serviceState(ServiceView s, boolean warmingUp) {
        if (warmingUp) {
            return ServiceState.UNKNOWN;
        }
        if (s.observeOnly()) {
            return ServiceState.OBSERVE_ONLY;
        }
        if (s.deploying()) {
            return ServiceState.DEPLOYING;
        }
        int declared = 0;
        int healthy = 0;
        int starting = 0;
        for (ReplicaView r : s.replicas()) {
            if (r.state() == ReplicaState.STOPPED_BY_OPERATOR || r.state() == ReplicaState.FINISHED) {
                continue;
            }
            declared++;
            if (r.state() == ReplicaState.HEALTHY) {
                healthy++;
            } else if (r.state() == ReplicaState.STARTING) {
                starting++;
            }
        }
        if (declared > 0 && healthy == declared) {
            return ServiceState.HEALTHY;
        }
        if (healthy > 0) {
            return ServiceState.DEGRADED;
        }
        if (starting > 0) {
            return ServiceState.STARTING;
        }
        return ServiceState.DOWN;
    }

    private ServiceStatus toStatus(ServiceView s, boolean warming, Map<String, HealthReading> fresh) {
        List<ReplicaStatus> replicas = new ArrayList<>();
        int declared = 0;
        int healthy = 0;
        for (ReplicaView r : s.replicas()) {
            replicas.add(toReplica(r, fresh == null ? null : fresh.get(r.slot())));
            if (r.state() != ReplicaState.STOPPED_BY_OPERATOR && r.state() != ReplicaState.FINISHED) {
                declared++;
            }
            if (r.state() == ReplicaState.HEALTHY) {
                healthy++;
            }
        }
        List<String> problems = new ArrayList<>(s.labelErrors());
        problems.addAll(s.blockingFindings());
        return new ServiceStatus(s.name(), serviceState(s, warming).label(), declared, healthy, clock.instant(),
                s.spec() == null ? null : s.spec().route(), s.spec() == null ? 0 : s.spec().weight(),
                s.spec() == null ? null : s.spec().check().name().toLowerCase(java.util.Locale.ROOT),
                s.spec() != null && s.spec().stateful(), s.observeOnly(), problems, s.deploying(),
                s.currentVersion(), s.previousVersion(), replicas);
    }

    private static ReplicaStatus toReplica(ReplicaView r, HealthReading fresh) {
        HealthReading reading = fresh != null ? fresh : r.lastReading();
        boolean stoppedOnPurpose = r.state() == ReplicaState.STOPPED_BY_OPERATOR || r.state() == ReplicaState.FINISHED;
        boolean reachable = !stoppedOnPurpose && reading != null && reading.reachable() && r.running();
        Map<String, Object> data = reachable && reading.ok() ? new LinkedHashMap<>(reading.data()) : Map.of();
        String reason = r.reason();
        if (reading != null && !reading.ok() && reading.error() != null && r.state() != ReplicaState.HEALTHY) {
            reason = r.reason() + (r.reason().contains(reading.error()) ? "" : "; last check: " + reading.error());
        }
        Instant checkedAt = reading == null ? null : reading.at();
        String container = r.containerId() == null ? null
                : r.containerId().length() > 12 ? r.containerId().substring(0, 12) : r.containerId();
        return new ReplicaStatus(r.slot(), container, r.state().label(), reachable, reason, r.stateSince(),
                r.lastSeenOk(), checkedAt, reading == null ? null : reading.responseMs(), r.cpuPercent(), r.memoryMb(),
                r.windowErrorRatePct(), r.windowRequests(), r.version(), r.startedAt(), r.imageRef(),
                r.openIncidentId(), data);
    }
}
