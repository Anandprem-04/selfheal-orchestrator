package com.selfheal.orchestrator.decide;

/**
 * Whether an action is possible for this failure right now, and why (or why not).
 * The reason is saved with every decision, so each choice can be explained later.
 */
public record Feasibility(boolean possible, String why) {

    public static Feasibility yes(String why) {
        return new Feasibility(true, why);
    }

    public static Feasibility no(String why) {
        return new Feasibility(false, why);
    }
}
