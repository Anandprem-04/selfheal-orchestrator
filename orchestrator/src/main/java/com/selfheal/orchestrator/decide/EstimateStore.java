package com.selfheal.orchestrator.decide;

import com.selfheal.orchestrator.config.SelfHealProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Keeps T (expected recovery time) and p (success chance) per service and action, and
 * learns them from every repair.
 *
 * <p><b>First guesses.</b> Before anything was measured:
 * <ul>
 *   <li>REROUTE: the configured values (2 s, 0.95).</li>
 *   <li>RESTART: the service's measured start-up time plus 1 s for stopping, when it is
 *       known (the time from a container's start to its first healthy check), otherwise
 *       the configured 20 s; p = 0.9.</li>
 *   <li>REPLACE: the RESTART time plus 4 s for creating the container; p = 0.9.</li>
 * </ul>
 * <b>Learning.</b> After a successful repair, T moves 30% towards the measured time
 * (T = 0.7 x T + 0.3 x measured) and p rises a little towards 0.99. After a failed
 * one, p is halved, as in the cost-based policy of Luo et al., so an action that keeps
 * failing quickly loses to the alternatives.
 */
public final class EstimateStore {

    public static final double MIN_CHANCE = 0.01;
    public static final double MAX_CHANCE = 0.99;

    /** One saved estimate, as stored in the estimates table. */
    public record Row(String service, String action, double expectedSeconds, double successChance, int samples) {
    }

    private final SelfHealProperties.Cost cost;
    private final Consumer<Row> saver;
    private final Map<String, Estimate> estimates = new ConcurrentHashMap<>();
    private final Map<String, Double> startupSeconds = new ConcurrentHashMap<>();

    /**
     * @param saver called after every change, to write the row to the records database
     */
    public EstimateStore(SelfHealProperties.Cost cost, Consumer<Row> saver) {
        this.cost = cost;
        this.saver = saver;
    }

    /** Loads the estimates saved by an earlier run. */
    public void load(List<Row> rows) {
        for (Row row : rows) {
            estimates.put(key(row.service(), row.action()),
                    new Estimate(row.expectedSeconds(), clamp(row.successChance()), row.samples()));
        }
    }

    public Estimate get(String service, String action) {
        Estimate known = estimates.get(key(service, action));
        return known != null ? known : initial(service, action);
    }

    /** Remembers how long a replica of the service took from start to its first healthy check. */
    public void observeStartup(String service, double seconds) {
        if (seconds <= 0 || seconds > 3600) {
            return;
        }
        startupSeconds.merge(service, seconds, (old, now) -> 0.7 * old + 0.3 * now);
    }

    public void recordSuccess(String service, String action, double measuredSeconds) {
        Estimate old = get(service, action);
        double seconds = measuredSeconds > 0 ? 0.7 * old.expectedSeconds() + 0.3 * measuredSeconds : old.expectedSeconds();
        double chance = clamp(old.successChance() + 0.1 * (MAX_CHANCE - old.successChance()));
        put(service, action, new Estimate(seconds, chance, old.samples() + 1));
    }

    public void recordFailure(String service, String action) {
        Estimate old = get(service, action);
        put(service, action, new Estimate(old.expectedSeconds(), clamp(old.successChance() / 2.0), old.samples() + 1));
    }

    /** Every estimate, for the dashboard and the research data. */
    public List<Row> all() {
        List<Row> rows = new ArrayList<>();
        estimates.forEach((k, e) -> {
            String[] parts = k.split("\u0000", 2);
            rows.add(new Row(parts[0], parts[1], e.expectedSeconds(), e.successChance(), e.samples()));
        });
        return rows;
    }

    private Estimate initial(String service, String action) {
        switch (action) {
            case "REROUTE":
                return new Estimate(cost.getReroute().getInitialSeconds(), cost.getReroute().getInitialSuccess(), 0);
            case "RESTART": {
                Double startup = startupSeconds.get(service);
                double seconds = startup != null ? startup + 1.0 : cost.getRestart().getInitialSeconds();
                return new Estimate(seconds, cost.getRestart().getInitialSuccess(), 0);
            }
            case "REPLACE": {
                double seconds = get(service, "RESTART").expectedSeconds() + cost.getReplaceExtraSeconds();
                return new Estimate(seconds, cost.getReplace().getInitialSuccess(), 0);
            }
            default:
                return new Estimate(cost.getRestart().getInitialSeconds(), 0.5, 0);
        }
    }

    private void put(String service, String action, Estimate estimate) {
        estimates.put(key(service, action), estimate);
        saver.accept(new Row(service, action, estimate.expectedSeconds(), estimate.successChance(), estimate.samples()));
    }

    private static String key(String service, String action) {
        return service + "\u0000" + action;
    }

    private static double clamp(double chance) {
        return Math.max(MIN_CHANCE, Math.min(MAX_CHANCE, chance));
    }
}
