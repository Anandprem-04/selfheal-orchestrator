package com.selfheal.orchestrator.decide;

/**
 * What the orchestrator expects of one action on one service, learned from past repairs.
 *
 * @param expectedSeconds T(s,a): seconds from starting the action until the replica is healthy
 * @param successChance   p(s,a): chance the action works, from 0.01 to 0.99
 * @param samples         how many repairs this is based on; 0 means it is still the first guess
 */
public record Estimate(double expectedSeconds, double successChance, int samples) {
}
