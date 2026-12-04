package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.decide.DecisionInput;
import com.selfheal.orchestrator.decide.Feasibility;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.platform.PlatformException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Restarts the replica's container, then waits until it passes its checks.
 *
 * <p>Steps, each written to the journal first:
 * <ol>
 *   <li>DRAIN: if the process is still alive (a freeze or slowness), wait 5 seconds so
 *       requests in progress can finish (EC-15). The replica is already out of the
 *       gateway's list.</li>
 *   <li>RESTART: ask Docker to restart it, allowing 10 seconds for a clean stop. A paused
 *       container is unpaused first.</li>
 *   <li>Wait for two good checks, for at most the start-up grace plus 30 seconds.</li>
 * </ol>
 * If Docker itself already restarted the container after the failure (a restart policy
 * on the service), no second restart is sent; the action only waits for health.
 */
public final class RestartAction implements RecoveryAction {

    public static final String NAME = "RESTART";

    private final double resourceCost;

    public RestartAction(double resourceCost) {
        this.resourceCost = resourceCost;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public double resourceCost() {
        return resourceCost;
    }

    @Override
    public Feasibility feasibility(DecisionInput input) {
        return Feasibility.yes(input.stateful()
                ? "always possible; the only action for a stateful service"
                : "always possible while no brake is on");
    }

    @Override
    public ActionResult run(ActionContext ctx) {
        Outcome outcome = restartAndWait(ctx);
        return ActionResult.of(outcome.healthy(), outcome.note(),
                new EstimateUpdate(NAME, outcome.healthy(), outcome.seconds()));
    }

    /** The result of one restart, also used by {@link RerouteAction} for its background restart. */
    record Outcome(boolean healthy, String note, double seconds) {
    }

    Outcome restartAndWait(ActionContext ctx) {
        ReplicaView replica = ctx.replica();
        String containerId = replica.containerId();
        Optional<ContainerInfo> info;
        try {
            info = ctx.platform().inspect(containerId);
        } catch (PlatformException e) {
            return new Outcome(false, "Docker not reachable: " + e.getMessage(), 0);
        }
        if (info.isEmpty()) {
            return new Outcome(false, "the container no longer exists", 0);
        }
        Instant started = ctx.clock().instant();
        boolean alreadyRestarted = info.get().running() && !info.get().paused() && info.get().startedAt() != null
                && info.get().startedAt().isAfter(ctx.detectedAt());
        try {
            if (alreadyRestarted) {
                started = info.get().startedAt();
            } else {
                if (ctx.shouldDrain()) {
                    ctx.journal().run(ctx.incidentId(), replica, "DRAIN",
                            Map.of("seconds", ctx.settings().getDrainSeconds()),
                            () -> ctx.hooks().pause(Duration.ofSeconds(ctx.settings().getDrainSeconds())));
                }
                started = ctx.clock().instant();
                ctx.journal().run(ctx.incidentId(), replica, "RESTART",
                        Map.of("stop_timeout_seconds", ctx.settings().getStopTimeoutSeconds()),
                        () -> ctx.platform().restart(containerId, ctx.settings().getStopTimeoutSeconds()));
                ctx.hooks().restarted(replica, NAME, ctx.failureType());
            }
        } catch (PlatformException e) {
            return new Outcome(false, "restart refused by Docker: " + e.getMessage(), 0);
        }
        boolean healthy = ctx.hooks().awaitHealthy(replica.slot(), started, ctx.recoveryLimit());
        double seconds = Duration.between(started, ctx.clock().instant()).toMillis() / 1000.0;
        String note = healthy
                ? (alreadyRestarted ? "Docker had already restarted it; healthy after " : "healthy again after ")
                + String.format(java.util.Locale.ROOT, "%.1f s", seconds)
                : "not healthy within " + ctx.recoveryLimit().getSeconds() + " s after the restart";
        return new Outcome(healthy, note, seconds);
    }
}
