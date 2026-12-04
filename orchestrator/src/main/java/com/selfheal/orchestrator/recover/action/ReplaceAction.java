package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.decide.DecisionInput;
import com.selfheal.orchestrator.decide.Feasibility;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.platform.PlatformException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Replaces the replica with an exact clone (same image ID, settings, labels and
 * networks), keeping the same name. Used only after a restart has failed, because
 * building a new container is the riskiest action (architecture Part 6.4).
 *
 * <p>The replica count never rises: the old container is stopped before the clone
 * starts, and kept (renamed) until the clone is healthy, so it can be put back if the
 * clone fails. Steps, each journaled first:
 * <ol>
 *   <li>DRAIN (if the process is alive), STOP_OLD, RENAME_OLD to {@code <name>-old-<time>}</li>
 *   <li>CREATE_NEW with the original name, START_NEW, wait for health</li>
 *   <li>Healthy: REMOVE_OLD. Not healthy: ROLLBACK (remove the clone, rename and start
 *       the old one)</li>
 * </ol>
 * If the orchestrator crashes in between, recover/Reconciler finishes or undoes it from
 * the leftover {@code -old-} container (BP-02).
 */
public final class ReplaceAction implements RecoveryAction {

    public static final String NAME = "REPLACE";
    private static final Logger LOG = Logger.getLogger(ReplaceAction.class.getName());

    private final double resourceCost;

    public ReplaceAction(double resourceCost) {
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
        if (input.stateful()) {
            return Feasibility.no("stateful service (selfheal.stateful): a new container could start without its data");
        }
        if (input.failedRestarts() < 1) {
            return Feasibility.no("used only after a restart has failed");
        }
        if (input.cloneRefusal() != null) {
            return Feasibility.no("the container may not be cloned: it " + input.cloneRefusal());
        }
        if (!input.memoryForReplace()) {
            return Feasibility.no("not enough free memory on the server for a new container");
        }
        return Feasibility.yes("restart failed " + input.failedRestarts() + " time(s); an exact clone may help");
    }

    @Override
    public ActionResult run(ActionContext ctx) {
        ReplicaView replica = ctx.replica();
        String oldId = replica.containerId();
        String name = replica.slot();
        String leftoverName = name + "-old-" + ctx.clock().instant().getEpochSecond();
        String newId = null;
        boolean renamed = false;
        try {
            if (ctx.shouldDrain()) {
                ctx.journal().run(ctx.incidentId(), replica, "DRAIN", Map.of("seconds", ctx.settings().getDrainSeconds()),
                        () -> ctx.hooks().pause(Duration.ofSeconds(ctx.settings().getDrainSeconds())));
            }
            ctx.journal().run(ctx.incidentId(), replica, "STOP_OLD", Map.of(),
                    () -> ctx.platform().stop(oldId, ctx.settings().getStopTimeoutSeconds()));
            ctx.journal().run(ctx.incidentId(), replica, "RENAME_OLD", Map.of("to", leftoverName),
                    () -> ctx.platform().rename(oldId, leftoverName));
            renamed = true;
            newId = ctx.journal().step(ctx.incidentId(), replica, "CREATE_NEW", Map.of("name", name),
                    () -> ctx.platform().createClone(oldId, name));
            String created = newId;
            Instant started = ctx.clock().instant();
            ctx.journal().run(ctx.incidentId(), replica, "START_NEW", Map.of("container", created),
                    () -> ctx.platform().start(created));
            ctx.hooks().restarted(replica, NAME, ctx.failureType());

            boolean healthy = ctx.hooks().awaitHealthy(name, started, ctx.recoveryLimit());
            double seconds = Duration.between(started, ctx.clock().instant()).toMillis() / 1000.0;
            if (healthy) {
                ctx.journal().run(ctx.incidentId(), replica, "REMOVE_OLD", Map.of("container", oldId),
                        () -> ctx.platform().remove(oldId));
                return ActionResult.of(true, String.format(java.util.Locale.ROOT,
                        "replaced by an exact clone, healthy after %.1f s", seconds),
                        new EstimateUpdate(NAME, true, seconds));
            }
            rollback(ctx, oldId, created, name, true);
            return ActionResult.of(false, "the clone was not healthy within " + ctx.recoveryLimit().getSeconds()
                    + " s; the old container was put back", new EstimateUpdate(NAME, false, 0));
        } catch (PlatformException e) {
            rollback(ctx, oldId, newId, name, renamed);
            return ActionResult.of(false, "replace failed: " + e.getMessage() + "; the old container was put back",
                    new EstimateUpdate(NAME, false, 0));
        }
    }

    /** Puts the old container back: removes the clone if one was made, restores the name, starts it. */
    private void rollback(ActionContext ctx, String oldId, String newId, String name, boolean renamed) {
        try {
            ctx.journal().run(ctx.incidentId(), ctx.replica(), "ROLLBACK", Map.of("old", oldId), () -> {
                if (newId != null) {
                    ctx.platform().remove(newId);
                }
                if (renamed) {
                    ctx.platform().rename(oldId, name);
                }
                ctx.platform().start(oldId);
            });
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Rollback of " + name + " did not complete; the reconciler will finish it on the next start", e);
        }
    }
}
