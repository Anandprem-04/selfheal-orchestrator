package com.selfheal.orchestrator.decide;

import com.selfheal.orchestrator.recover.action.RecoveryAction;

import java.util.ArrayList;
import java.util.List;

/**
 * Picks the repair for one failure: asks every action whether it is possible, prices
 * each possible one with the {@link CostModel}, and chooses the cheapest.
 *
 * <p>Brakes are checked before this is called (recover/RecoveryExecutor), so the engine
 * only compares actions. New actions join simply by being in the list given to the
 * constructor (architecture Part 12.1).
 */
public final class DecisionEngine {

    private final List<RecoveryAction> actions;
    private final CostModel costModel;
    private final EstimateStore estimates;

    public DecisionEngine(List<RecoveryAction> actions, CostModel costModel, EstimateStore estimates) {
        this.actions = List.copyOf(actions);
        this.costModel = costModel;
        this.estimates = estimates;
    }

    /** The result: every option considered, and the chosen one (null when none was possible). */
    public record Decision(List<ActionOption> options, ActionOption chosen) {
    }

    public Decision decide(DecisionInput input) {
        List<ActionOption> options = new ArrayList<>();
        ActionOption best = null;
        for (RecoveryAction action : actions) {
            Feasibility feasibility = action.feasibility(input);
            Estimate estimate = estimates.get(input.service(), action.name());
            ActionOption option = costModel.price(action.name(), action.resourceCost(), input.weight(), estimate, feasibility);
            options.add(option);
            if (option.possible() && (best == null || option.total() < best.total())) {
                best = option;
            }
        }
        return new Decision(options, best);
    }

    public RecoveryAction action(String name) {
        for (RecoveryAction action : actions) {
            if (action.name().equals(name)) {
                return action;
            }
        }
        throw new IllegalArgumentException("Unknown action " + name);
    }
}
