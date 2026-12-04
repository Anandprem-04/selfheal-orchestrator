package com.selfheal.orchestrator.recover.action;

import java.util.List;

/**
 * The outcome of running one action.
 *
 * @param success true when the replica is healthy again
 * @param note    what happened, in plain words; saved with the decision
 * @param updates what to learn for the cost model
 */
public record ActionResult(boolean success, String note, List<EstimateUpdate> updates) {

    public ActionResult {
        updates = List.copyOf(updates);
    }

    public static ActionResult of(boolean success, String note, EstimateUpdate... updates) {
        return new ActionResult(success, note, List.of(updates));
    }
}
