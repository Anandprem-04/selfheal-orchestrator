package com.selfheal.orchestrator.decide;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One action that was considered for a failure, with every part of its cost.
 *
 * <pre>
 *   total = resource + downtimeCost + riskCost
 *         = R(a)     + w x d x T    + (1 - p) x F
 * </pre>
 *
 * @param action          REROUTE, RESTART or REPLACE (or any future action)
 * @param possible        whether it could be chosen
 * @param why             the feasibility reason
 * @param resource        R(a)
 * @param expectedSeconds T(s,a)
 * @param successChance   p(s,a)
 * @param failurePenalty  F_s
 * @param downtimeCost    w x d x T
 * @param riskCost        (1 - p) x F
 * @param total           expected cost E[C(s,a)]
 */
public record ActionOption(
        String action,
        boolean possible,
        String why,
        double resource,
        double expectedSeconds,
        double successChance,
        double failurePenalty,
        double downtimeCost,
        double riskCost,
        double total) {

    /** The shape saved in the decisions table's options column and returned by the API. */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("action", action);
        map.put("possible", possible);
        map.put("why", why);
        map.put("resource", round(resource));
        map.put("expected_seconds", round(expectedSeconds));
        map.put("success_chance", round(successChance));
        map.put("failure_penalty", round(failurePenalty));
        map.put("downtime_cost", round(downtimeCost));
        map.put("risk_cost", round(riskCost));
        map.put("total", round(total));
        return map;
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
