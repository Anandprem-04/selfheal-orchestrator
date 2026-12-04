package com.selfheal.orchestrator.preflight;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceView;
import com.selfheal.orchestrator.monitor.check.CheckTarget;
import com.selfheal.orchestrator.monitor.check.HealthChecker;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Checks each service's setup and reports problems before they cause failures
 * (architecture Part 9, checklist section 4).
 *
 * <p>Runs when a service is first found and once a minute after that, so a fixed
 * problem disappears from the dashboard on its own. It reads Docker's details of one
 * container and, once a replica is past its start-up grace, checks its health URL once.
 * Findings at level ERROR put the service in observe-only until they are fixed.
 */
public final class PreflightChecker {

    private static final Logger LOG = Logger.getLogger(PreflightChecker.class.getName());

    private final List<PreflightRule> rules;
    private final PlatformAdapter platform;
    private final HealthChecker httpChecker;
    private final String orchestratorService;
    private final Clock clock;

    public PreflightChecker(List<PreflightRule> rules, PlatformAdapter platform, HealthChecker httpChecker,
                            String orchestratorService, Clock clock) {
        this.rules = List.copyOf(rules);
        this.platform = platform;
        this.httpChecker = httpChecker;
        this.orchestratorService = orchestratorService;
        this.clock = clock;
    }

    public List<PreflightFinding> check(ServiceView service, List<ServiceView> allServices) {
        ContainerInfo container = null;
        ReplicaView probeTarget = null;
        Instant now = clock.instant();
        for (ReplicaView replica : service.replicas()) {
            if (container == null && replica.containerId() != null) {
                try {
                    container = platform.inspect(replica.containerId()).orElse(null);
                } catch (PlatformException e) {
                    LOG.fine(() -> "Pre-flight could not inspect " + replica.slot() + ": " + e.getMessage());
                }
            }
            Instant graceFrom = replica.startedAt() == null ? now : replica.startedAt();
            boolean pastGrace = service.spec() != null
                    && now.isAfter(graceFrom.plus(Duration.ofSeconds(service.spec().startupGraceSeconds())));
            if (probeTarget == null && replica.running() && !replica.paused() && (replica.passedSinceStart() || pastGrace)) {
                probeTarget = replica;
            }
        }
        HealthReading probe = null;
        if (probeTarget != null && service.spec() != null && service.spec().check() == CheckType.HTTP
                && service.spec().healthPort() != null) {
            probe = httpChecker.check(new CheckTarget(probeTarget.slot(), service.spec().check(), probeTarget.ip(),
                    service.spec().healthPort(), service.spec().healthPath(), true));
        }
        PreflightContext context = new PreflightContext(service, container, allServices, probe, orchestratorService);
        List<PreflightFinding> findings = new ArrayList<>();
        for (PreflightRule rule : rules) {
            try {
                findings.addAll(rule.check(context));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Pre-flight rule " + rule.getClass().getSimpleName() + " failed", e);
            }
        }
        return findings;
    }
}
