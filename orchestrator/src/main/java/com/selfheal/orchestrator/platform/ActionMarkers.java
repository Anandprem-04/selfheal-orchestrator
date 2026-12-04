package com.selfheal.orchestrator.platform;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers which container events the orchestrator caused itself.
 *
 * <p>When the orchestrator restarts a replica, Docker reports "kill", "die" and
 * "start" for it, exactly as if something had gone wrong. Before every action, the
 * container is marked here for a short time; events for a marked container are not
 * treated as failures or as an operator's stop.
 *
 * <p>The chaos feature uses a second kind of mark: a chaos "kill" must look like a
 * real crash, not like an operator stopping the container, so its "kill" event is
 * ignored and its "die" event is handled as a crash.
 */
public final class ActionMarkers {

    private static final Duration OWN_ACTION_WINDOW = Duration.ofSeconds(90);
    private static final Duration CHAOS_WINDOW = Duration.ofSeconds(30);

    private final Clock clock;
    private final Map<String, Instant> ownActions = new ConcurrentHashMap<>();
    private final Map<String, Instant> chaosCrashes = new ConcurrentHashMap<>();

    public ActionMarkers(Clock clock) {
        this.clock = clock;
    }

    public void markOwnAction(String containerId) {
        ownActions.put(containerId, clock.instant().plus(OWN_ACTION_WINDOW));
    }

    public void clearOwnAction(String containerId) {
        ownActions.remove(containerId);
    }

    public boolean isOwnAction(String containerId) {
        Instant until = ownActions.get(containerId);
        if (until == null) {
            return false;
        }
        if (clock.instant().isAfter(until)) {
            ownActions.remove(containerId);
            return false;
        }
        return true;
    }

    public void markChaosCrash(String containerId) {
        chaosCrashes.put(containerId, clock.instant().plus(CHAOS_WINDOW));
    }

    public boolean isChaosCrash(String containerId) {
        Instant until = chaosCrashes.get(containerId);
        if (until == null) {
            return false;
        }
        if (clock.instant().isAfter(until)) {
            chaosCrashes.remove(containerId);
            return false;
        }
        return true;
    }

    public void clearChaosCrash(String containerId) {
        chaosCrashes.remove(containerId);
    }
}
