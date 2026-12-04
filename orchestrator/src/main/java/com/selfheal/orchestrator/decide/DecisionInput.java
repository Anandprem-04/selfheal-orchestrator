package com.selfheal.orchestrator.decide;

import com.selfheal.orchestrator.model.FailureType;

/**
 * The facts the decision is based on, gathered by recover/RecoveryExecutor.
 *
 * @param service                compose service name
 * @param weight                 importance 1 to 5 (label selfheal.weight)
 * @param stateful               restart only, never replace (label selfheal.stateful)
 * @param routed                 the service receives traffic through the gateway
 * @param attempt                1 for the first repair of this failure, 2 after one failed, and so on
 * @param failedRestarts         restarts already tried for this failure without success
 * @param failureType            what went wrong
 * @param healthySiblingWithRoom another replica is healthy and below the CPU limit for reroute
 * @param siblingNote            a short description of the siblings, for the decision record
 * @param cloneRefusal           why the replica may not be cloned, or null when it may
 * @param memoryForReplace       the server has free memory for one more container
 */
public record DecisionInput(
        String service,
        int weight,
        boolean stateful,
        boolean routed,
        int attempt,
        int failedRestarts,
        FailureType failureType,
        boolean healthySiblingWithRoom,
        String siblingNote,
        String cloneRefusal,
        boolean memoryForReplace) {
}
