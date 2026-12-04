package com.selfheal.orchestrator.decide;

/**
 * Works out the expected cost of one action (architecture Part 6.5):
 *
 * <pre>
 *   E[C(s, a)] = R(a) + w_s x d x T(s, a) + (1 - p(s, a)) x F_s
 *   F_s        = w_s x d x failurePenaltySeconds
 * </pre>
 *
 * Worked example with the default settings (d = 1, failurePenaltySeconds = 30) for
 * payment (weight 5, so F = 150) when a replica freezes:
 * <pre>
 *   reroute: 1 + 5 x 1 x 2  + 0.05 x 150 =  18.5   (chosen)
 *   restart: 5 + 5 x 1 x 19 + 0.10 x 150 = 115.0
 * </pre>
 * After that restart fails, p(restart) halves to 0.45:
 * <pre>
 *   restart: 5 + 95 + 0.55 x 150 = 182.5
 *   replace: 8 + 5 x 1 x 23 + 0.10 x 150 = 138.0   (chosen)
 * </pre>
 * These numbers are checked by CostModelTest.
 */
public final class CostModel {

    private final double downtimeCostPerSecond;
    private final double failurePenaltySeconds;

    public CostModel(double downtimeCostPerSecond, double failurePenaltySeconds) {
        this.downtimeCostPerSecond = downtimeCostPerSecond;
        this.failurePenaltySeconds = failurePenaltySeconds;
    }

    /** F_s: the cost if the action fails, which is the downtime of the attempt plus the next try. */
    public double failurePenalty(int weight) {
        return weight * downtimeCostPerSecond * failurePenaltySeconds;
    }

    public ActionOption price(String action, double resource, int weight, Estimate estimate, Feasibility feasibility) {
        double penalty = failurePenalty(weight);
        double downtime = weight * downtimeCostPerSecond * estimate.expectedSeconds();
        double risk = (1.0 - estimate.successChance()) * penalty;
        return new ActionOption(action, feasibility.possible(), feasibility.why(), resource,
                estimate.expectedSeconds(), estimate.successChance(), penalty, downtime, risk,
                resource + downtime + risk);
    }
}
