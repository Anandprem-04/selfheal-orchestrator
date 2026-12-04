package com.selfheal.orchestrator.recover;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.decide.ActionOption;
import com.selfheal.orchestrator.decide.DecisionEngine;
import com.selfheal.orchestrator.decide.DecisionInput;
import com.selfheal.orchestrator.decide.EstimateStore;
import com.selfheal.orchestrator.detect.CrashLoopGuard;
import com.selfheal.orchestrator.detect.SharedFailureBrake;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.FailureType;
import com.selfheal.orchestrator.model.ReplicaState;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceView;
import com.selfheal.orchestrator.notify.AlertService;
import com.selfheal.orchestrator.notify.LogCapture;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;
import com.selfheal.orchestrator.recover.action.ActionContext;
import com.selfheal.orchestrator.recover.action.ActionResult;
import com.selfheal.orchestrator.recover.action.EstimateUpdate;
import com.selfheal.orchestrator.recover.action.RecoveryAction;
import com.selfheal.orchestrator.recover.action.RecoveryHooks;
import com.selfheal.orchestrator.recover.action.RestartAction;
import com.selfheal.orchestrator.recover.action.RerouteAction;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.store.Records;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs the repair of one failed replica from start to finish, on its own thread
 * (architecture Part 6.4):
 * <ol>
 *   <li>Check the brakes: shared failure (pause everything) and crash loop (stop this
 *       replica).</li>
 *   <li>Gather the facts and let {@link DecisionEngine} pick the cheapest action.
 *       Save the decision with every option and its cost.</li>
 *   <li>Run the action; it journals every step and waits for health.</li>
 *   <li>Learn from the result (decide/EstimateStore) and report it.</li>
 *   <li>If it failed, try again with the next decision, up to 3 attempts; then mark the
 *       replica needs-attention.</li>
 * </ol>
 * The replica was already taken out of the gateway's list by the engine when the
 * failure was detected, so customers were moved before any of this started.
 */
public final class RecoveryExecutor implements RecoveryHooks {

    private static final Logger LOG = Logger.getLogger(RecoveryExecutor.class.getName());

    private final ServiceRegistry registry;
    private final PlatformAdapter platform;
    private final DecisionEngine decisions;
    private final EstimateStore estimates;
    private final ActionJournal journal;
    private final RecordStore store;
    private final AlertService alerts;
    private final SharedFailureBrake sharedBrake;
    private final CrashLoopGuard crashLoop;
    private final LogCapture logCapture;
    private final ReplicaStateWriter writer;
    private final Executor pool;
    private final SelfHealProperties settings;
    private final Clock clock;

    public RecoveryExecutor(ServiceRegistry registry, PlatformAdapter platform, DecisionEngine decisions,
                            EstimateStore estimates, ActionJournal journal, RecordStore store, AlertService alerts,
                            SharedFailureBrake sharedBrake, CrashLoopGuard crashLoop, LogCapture logCapture,
                            ReplicaStateWriter writer, Executor pool, SelfHealProperties settings, Clock clock) {
        this.registry = registry;
        this.platform = platform;
        this.decisions = decisions;
        this.estimates = estimates;
        this.journal = journal;
        this.store = store;
        this.alerts = alerts;
        this.sharedBrake = sharedBrake;
        this.crashLoop = crashLoop;
        this.logCapture = logCapture;
        this.writer = writer;
        this.pool = pool;
        this.settings = settings;
        this.clock = clock;
    }

    /** A new incident id: short, sortable by time, unique. */
    public static String newIncidentId(Instant now) {
        return "inc-" + now.getEpochSecond() + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    /**
     * Starts the repair of one replica in the background. Called by the engine, which has
     * already set the replica's open incident id and removed it from routing.
     */
    public void start(String incidentId, String slot, FailureType type, String reason, Instant detectedAt, Instant routedOutAt) {
        pool.execute(() -> {
            try {
                runIncident(incidentId, slot, type, reason, detectedAt, routedOutAt);
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, "Repair of " + slot + " stopped by an unexpected error", e);
                writer.markNeedsAttention(slot, "the repair stopped because of an internal error: " + e.getMessage(), type);
            }
        });
    }

    void runIncident(String incidentId, String slot, FailureType type, String reason, Instant detectedAt, Instant routedOutAt) {
        registry.replicaSnapshot(slot).ifPresent(r -> journal.run(incidentId, r, "ROUTE_REMOVE",
                Map.of("note", "taken out of the gateway list when the failure was detected"), () -> { }));
        int failedRestarts = 0;
        int maxAttempts = settings.getRecovery().getMaxAttempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Optional<ReplicaView> current = registry.replicaSnapshot(slot);
            if (current.isEmpty()) {
                LOG.info(() -> slot + " no longer exists; repair ended");
                return;
            }
            ReplicaView replica = current.get();
            Optional<ServiceView> service = registry.snapshot(replica.service());
            if (service.isEmpty() || service.get().spec() == null) {
                writer.closeIncident(slot);
                return;
            }
            ServiceView group = service.get();
            Instant now = clock.instant();

            if (sharedBrake.engaged()) {
                saveSkipped(incidentId, attempt, replica, type, reason, detectedAt,
                        "shared-failure brake is on: " + sharedBrake.reason());
                writer.closeIncident(slot);
                return;
            }
            if (crashLoop.looping(slot, now)) {
                String why = "restarted " + crashLoop.countSince(slot, now.minus(Duration.ofMinutes(
                        settings.getBrakes().getCrashLoopWindowMinutes()))) + " times in "
                        + settings.getBrakes().getCrashLoopWindowMinutes() + " minutes: crash loop, healing stopped";
                saveSkipped(incidentId, attempt, replica, type, reason, detectedAt, why);
                writer.markNeedsAttention(slot, why, type);
                alerts.raise(Alert.Level.CRITICAL, "CRASH_LOOP", replica.service(), slot,
                        slot + " is in a crash loop", why + ". Last reason: " + reason);
                return;
            }

            DecisionInput input = buildInput(group, replica, type, attempt, failedRestarts);
            DecisionEngine.Decision decision = decisions.decide(input);
            List<Map<String, Object>> options = new ArrayList<>();
            for (ActionOption option : decision.options()) {
                options.add(option.toMap());
            }
            ActionOption chosen = decision.chosen();
            long decisionId = store.saveDecision(new Records.Decision(0, incidentId, attempt, replica.service(), slot,
                    replica.containerId(), type.name(), reason, options, chosen == null ? null : chosen.action(),
                    chosen == null ? null : chosen.total(), "PENDING", "", detectedAt, now, null, null));

            if (chosen == null) {
                String why = "no repair is possible: " + describe(decision);
                store.finishDecision(decisionId, "FAILED", why, clock.instant(), null);
                writer.markNeedsAttention(slot, why, type);
                alerts.raise(Alert.Level.CRITICAL, "NEEDS_ATTENTION", replica.service(), slot, slot + " needs attention", why);
                return;
            }

            LOG.info(() -> String.format(Locale.ROOT, "Repairing %s (attempt %d): %s chosen at cost %.1f; %s",
                    slot, input.attempt(), chosen.action(), chosen.total(), describe(decision)));
            writer.markRecovering(slot, incidentId, chosen.action());
            if (attempt == 1 && group.spec().logsCapture()) {
                logCapture.capture(incidentId, replica.service(), slot, replica.containerId());
            }

            RecoveryAction action = decisions.action(chosen.action());
            ActionResult result = action.run(new ActionContext(incidentId, attempt, type, detectedAt, routedOutAt,
                    replica, group.spec(), platform, journal, this, settings.getRecovery(), clock));
            for (EstimateUpdate update : result.updates()) {
                if (update.success()) {
                    estimates.recordSuccess(replica.service(), update.action(), update.seconds());
                } else {
                    estimates.recordFailure(replica.service(), update.action());
                }
            }

            Instant finished = clock.instant();
            if (result.success()) {
                long recoveryMs = Duration.between(detectedAt, finished).toMillis();
                store.finishDecision(decisionId, "SUCCEEDED", result.note(), finished, recoveryMs);
                writer.markRecovered(slot, "recovered by " + chosen.action().toLowerCase(Locale.ROOT));
                alerts.raise(Alert.Level.INFO, "RECOVERED", replica.service(), slot, slot + " recovered",
                        String.format(Locale.ROOT, "%s worked: %s. Total time from detection: %.1f s.",
                                chosen.action(), result.note(), recoveryMs / 1000.0));
                return;
            }
            store.finishDecision(decisionId, "FAILED", result.note(), finished, null);
            if (RestartAction.NAME.equals(chosen.action()) || RerouteAction.NAME.equals(chosen.action())) {
                failedRestarts++;
            }
            LOG.warning(() -> slot + ": " + chosen.action() + " did not work (" + result.note() + ")");
        }
        String why = maxAttempts + " repair attempts did not make it healthy; healing stopped";
        writer.markNeedsAttention(slot, why, type);
        String service = registry.replicaSnapshot(slot).map(ReplicaView::service).orElse(null);
        alerts.raise(Alert.Level.CRITICAL, "NEEDS_ATTENTION", service, slot, slot + " needs attention", why);
    }

    private DecisionInput buildInput(ServiceView group, ReplicaView replica, FailureType type, int attempt, int failedRestarts) {
        double maxCpu = settings.getRecovery().getRerouteMaxSiblingCpu();
        boolean siblingWithRoom = false;
        StringBuilder note = new StringBuilder();
        for (ReplicaView sibling : group.replicas()) {
            if (sibling.slot().equals(replica.slot())) {
                continue;
            }
            if (note.length() > 0) {
                note.append(", ");
            }
            note.append(sibling.slot()).append(' ').append(sibling.state().label());
            if (sibling.cpuPercent() != null) {
                note.append(String.format(Locale.ROOT, " at %.0f%% CPU", sibling.cpuPercent()));
            }
            if (sibling.state() == ReplicaState.HEALTHY && (sibling.cpuPercent() == null || sibling.cpuPercent() < maxCpu)) {
                siblingWithRoom = true;
            }
        }
        if (note.length() == 0) {
            note.append("the service has only this replica");
        }
        String refusal = null;
        boolean memoryOk = true;
        if (!group.spec().stateful() && failedRestarts > 0) {
            try {
                refusal = platform.cloneRefusal(replica.containerId()).orElse(null);
                memoryOk = hasMemoryFor(replica);
            } catch (PlatformException e) {
                refusal = "could not be inspected (" + e.getMessage() + ")";
            }
        }
        return new DecisionInput(group.name(), group.spec().weight(), group.spec().stateful(), group.spec().hasRoute(),
                attempt, failedRestarts, type, siblingWithRoom, note.toString(), refusal, memoryOk);
    }

    /** Free memory = server memory minus what all known replicas use (EC-33). Unknown counts as enough. */
    private boolean hasMemoryFor(ReplicaView replica) {
        long total = platform.hostMemoryBytes();
        if (total <= 0) {
            return true;
        }
        double usedMb = 0;
        for (ServiceView service : registry.snapshot()) {
            for (ReplicaView r : service.replicas()) {
                if (r.memoryMb() != null) {
                    usedMb += r.memoryMb();
                }
            }
        }
        long needed = replica.memoryLimitBytes() > 0 ? replica.memoryLimitBytes() : 256L * 1024 * 1024;
        long free = total - (long) (usedMb * 1024 * 1024);
        return free >= needed;
    }

    private void saveSkipped(String incidentId, int attempt, ReplicaView replica, FailureType type, String reason,
                             Instant detectedAt, String why) {
        long id = store.saveDecision(new Records.Decision(0, incidentId, attempt, replica.service(), replica.slot(),
                replica.containerId(), type.name(), reason, List.of(), null, null, "SKIPPED", why, detectedAt,
                clock.instant(), clock.instant(), null));
        LOG.info(() -> "Repair of " + replica.slot() + " skipped (decision " + id + "): " + why);
    }

    private static String describe(DecisionEngine.Decision decision) {
        StringBuilder sb = new StringBuilder();
        for (ActionOption o : decision.options()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(o.action().toLowerCase(Locale.ROOT)).append(' ');
            sb.append(o.possible() ? String.format(Locale.ROOT, "%.1f", o.total()) : "not possible (" + o.why() + ")");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ RecoveryHooks

    @Override
    public boolean awaitHealthy(String slot, Instant since, Duration limit) {
        Instant deadline = clock.instant().plus(limit);
        int needed = settings.getChecks().getHealthyAfter();
        while (clock.instant().isBefore(deadline)) {
            Optional<ReplicaView> view = registry.replicaSnapshot(slot);
            Optional<ServiceView> service = view.flatMap(v -> registry.snapshot(v.service()));
            if (view.isPresent() && service.isPresent() && service.get().spec() != null) {
                ReplicaView r = view.get();
                boolean process = service.get().spec().check() == CheckType.PROCESS;
                if (process) {
                    if (r.running() && r.startedAt() != null && r.startedAt().isAfter(since.minusSeconds(1))
                            && Duration.between(r.startedAt(), clock.instant()).getSeconds() >= 3) {
                        return true;
                    }
                } else if (r.running() && r.okInRow() >= needed && r.lastReading() != null
                        && r.lastReading().at().isAfter(since)) {
                    return true;
                }
            }
            pause(Duration.ofMillis(500));
        }
        return false;
    }

    @Override
    public void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void restarted(ReplicaView replica, String action, FailureType cause) {
        Instant now = clock.instant();
        crashLoop.record(replica.slot(), now);
        store.recordRestart(replica.service(), replica.slot(), replica.containerId(), action, cause.name(), now);
    }
}
