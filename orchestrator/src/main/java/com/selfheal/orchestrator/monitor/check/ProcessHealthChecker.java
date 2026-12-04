package com.selfheal.orchestrator.monitor.check;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.HealthReading;

import java.time.Clock;
import java.util.Map;

/**
 * For workers with no web port (label {@code selfheal.check: process}). Sends nothing
 * over the network: the replica is healthy while Docker reports it running. A crash is
 * noticed from Docker's "die" event within a second.
 */
public final class ProcessHealthChecker implements HealthChecker {

    private final Clock clock;

    public ProcessHealthChecker(Clock clock) {
        this.clock = clock;
    }

    @Override
    public CheckType type() {
        return CheckType.PROCESS;
    }

    @Override
    public HealthReading check(CheckTarget target) {
        if (target.running()) {
            return HealthReading.passed(clock.instant(), 0, 0, Map.of("status", "RUNNING"), null);
        }
        return HealthReading.failed(clock.instant(), true, 0, 0, "container is not running");
    }
}
