package com.selfheal.orchestrator.monitor;

import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.platform.PlatformAdapter;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;

/**
 * Reads CPU and memory of every running replica every 5 seconds.
 *
 * <p>The figures are used to check that a sibling has room before rerouting to it, to
 * check free memory before a replace (EC-33), for memory-trend alerts and for the
 * dashboard. Like health checks, readings never overlap per replica.
 */
public final class StatsCollector {

    private final PlatformAdapter platform;
    private final ExecutorService pool;
    private final BiConsumer<String, ContainerStats> sink;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public StatsCollector(PlatformAdapter platform, ExecutorService pool, BiConsumer<String, ContainerStats> sink) {
        this.platform = platform;
        this.pool = pool;
        this.sink = sink;
    }

    /** @param containersBySlot replica name to container ID, for running replicas */
    public void runRound(Map<String, String> containersBySlot) {
        containersBySlot.forEach((slot, containerId) -> {
            if (!inFlight.add(slot)) {
                return;
            }
            try {
                pool.execute(() -> {
                    try {
                        sink.accept(slot, platform.stats(containerId));
                    } catch (RuntimeException ignored) {
                        // The container may have stopped between listing and reading; the next round tries again
                    } finally {
                        inFlight.remove(slot);
                    }
                });
            } catch (RuntimeException rejected) {
                inFlight.remove(slot);
            }
        });
    }
}
