package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.decide.DecisionInput;
import com.selfheal.orchestrator.decide.Feasibility;

import java.time.Duration;
import java.util.Map;

/**
 * Lets the healthy siblings carry the traffic, then restarts the broken replica in the
 * background (architecture Part 6.4).
 *
 * <p>Customers notice almost nothing: the broken replica already left the gateway's list
 * when the failure was detected, so the expected downtime T is only the time that
 * took, about 2 seconds. That is why reroute usually costs far less than a plain
 * restart for a service with healthy siblings.
 *
 * <p>Possible only on the first attempt for a failure, for a service the gateway routes
 * to, and when a sibling is healthy with CPU below 70%. If the background restart fails,
 * the next attempt chooses between restart and replace.
 */
public final class RerouteAction implements RecoveryAction {

    public static final String NAME = "REROUTE";

    private final double resourceCost;
    private final RestartAction restart;

    public RerouteAction(double resourceCost, RestartAction restart) {
        this.resourceCost = resourceCost;
        this.restart = restart;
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
        if (input.attempt() > 1) {
            return Feasibility.no("customers were already moved on the first attempt; now the replica itself must be fixed");
        }
        if (!input.routed()) {
            return Feasibility.no("the service has no gateway route (selfheal.route), so there is no traffic to move");
        }
        if (!input.healthySiblingWithRoom()) {
            return Feasibility.no("no healthy sibling with room: " + input.siblingNote());
        }
        return Feasibility.yes("healthy sibling available: " + input.siblingNote());
    }

    @Override
    public ActionResult run(ActionContext ctx) {
        ctx.journal().run(ctx.incidentId(), ctx.replica(), "REROUTE",
                Map.of("note", "replica is out of the gateway list; siblings carry the traffic"), () -> { });
        double rerouteSeconds = Math.max(0.0,
                Duration.between(ctx.detectedAt(), ctx.routedOutAt()).toMillis() / 1000.0);
        RestartAction.Outcome background = restart.restartAndWait(ctx);
        return ActionResult.of(background.healthy(),
                "customers moved to siblings; background restart: " + background.note(),
                new EstimateUpdate(NAME, true, rerouteSeconds),
                new EstimateUpdate(RestartAction.NAME, background.healthy(), background.seconds()));
    }
}
