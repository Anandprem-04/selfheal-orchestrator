package com.selfheal.orchestrator.recover.action;

import com.selfheal.orchestrator.decide.DecisionInput;
import com.selfheal.orchestrator.decide.Feasibility;

/**
 * One kind of repair. Every action answers three questions (architecture Part 12.1):
 * is it possible right now, what does it cost in resources, and how is it run.
 * Its time and success estimates are kept per service in the estimates table.
 *
 * <p>Today: {@link RerouteAction}, {@link RestartAction}, {@link ReplaceAction}.
 * A future {@code ScaleUpAction} or {@code RollbackAction} is a new class implementing
 * this interface, added to the list in config/OrchestratorConfig, and switched off by
 * default.
 */
public interface RecoveryAction {

    /** Upper-case name stored in decisions and estimates, for example RESTART. */
    String name();

    /** R(a) in the cost model. */
    double resourceCost();

    Feasibility feasibility(DecisionInput input);

    /** Runs the repair. Must not throw: problems are returned as a failed result. */
    ActionResult run(ActionContext context);
}
