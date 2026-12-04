package com.selfheal.orchestrator.recover.action;

/**
 * What a repair taught about one action, applied to decide/EstimateStore afterwards.
 *
 * @param action  the action measured
 * @param success whether it worked
 * @param seconds how long it took; only used when it worked
 */
public record EstimateUpdate(String action, boolean success, double seconds) {
}
