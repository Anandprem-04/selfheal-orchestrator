package com.selfheal.orchestrator.monitor;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.monitor.check.CheckTarget;
import com.selfheal.orchestrator.monitor.check.HealthChecker;

import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Runs the health checks: every 2 seconds for every replica, in parallel, each with its
 * own timeout, so a frozen replica only affects its own result.
 *
 * <p>Checks never overlap: if a replica's previous check is still waiting, the next one
 * is skipped (BP-14). Results are handed to {@code sink}, which passes them to the engine.
 *
 * <p>{@link #checkNow} serves {@code POST /api/v1/services/{name}/check}: it checks a set
 * of replicas at once and waits a fixed time for all of them; a replica that has not
 * answered by then is returned as failed, never as an error.
 */
public final class HealthCheckScheduler {

    private final Map<CheckType, HealthChecker> checkers = new EnumMap<>(CheckType.class);
    private final ExecutorService pool;
    private final BiConsumer<String, HealthReading> sink;
    private final Clock clock;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public HealthCheckScheduler(List<HealthChecker> checkers, ExecutorService pool,
                                BiConsumer<String, HealthReading> sink, Clock clock) {
        for (HealthChecker checker : checkers) {
            this.checkers.put(checker.type(), checker);
        }
        this.pool = pool;
        this.sink = sink;
        this.clock = clock;
    }

    /** Starts one round of checks. Returns at once; results arrive through the sink. */
    public void runRound(List<CheckTarget> targets) {
        for (CheckTarget target : targets) {
            HealthChecker checker = checkers.get(target.type());
            if (checker == null) {
                continue;
            }
            if (target.type() == CheckType.PROCESS) {
                sink.accept(target.slot(), checker.check(target));
                continue;
            }
            if (!inFlight.add(target.slot())) {
                continue;
            }
            try {
                pool.execute(() -> {
                    try {
                        sink.accept(target.slot(), checker.check(target));
                    } finally {
                        inFlight.remove(target.slot());
                    }
                });
            } catch (RuntimeException rejected) {
                inFlight.remove(target.slot());
            }
        }
    }

    /** Checks every target now and waits up to {@code wait} for all answers. */
    public Map<String, HealthReading> checkNow(List<CheckTarget> targets, Duration wait) {
        Map<String, CompletableFuture<HealthReading>> futures = new LinkedHashMap<>();
        for (CheckTarget target : targets) {
            HealthChecker checker = checkers.get(target.type());
            if (checker == null) {
                continue;
            }
            futures.put(target.slot(), CompletableFuture.supplyAsync(() -> checker.check(target), pool));
        }
        long deadline = System.nanoTime() + wait.toNanos();
        Map<String, HealthReading> results = new LinkedHashMap<>();
        for (Map.Entry<String, CompletableFuture<HealthReading>> entry : futures.entrySet()) {
            long remaining = Math.max(0, deadline - System.nanoTime());
            HealthReading reading;
            try {
                reading = entry.getValue().get(remaining, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                reading = HealthReading.failed(clock.instant(), false, 0, wait.toMillis(), "check interrupted");
            } catch (Exception e) {
                reading = HealthReading.failed(clock.instant(), false, 0, wait.toMillis(),
                        "no answer within " + wait.toMillis() + " ms");
            }
            results.put(entry.getKey(), reading);
            sink.accept(entry.getKey(), reading);
        }
        return results;
    }
}
