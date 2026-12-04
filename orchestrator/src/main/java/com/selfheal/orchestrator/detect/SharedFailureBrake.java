package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * The shared-failure brake (architecture Part 6.3, breakpoint BP-04).
 *
 * <p>If more than one third of all replicas turn failed or degraded within 10 seconds,
 * the cause is almost certainly shared: the database, the network, a traffic flood or
 * the server. Restarting everything would make it worse. While the brake is on, no new
 * repair starts and routing stays as it is.
 *
 * <p>It releases on its own once fewer than one third are broken for 60 seconds, or when
 * a person presses "resume" on the dashboard. A single broken replica never engages it,
 * however small the system.
 */
public final class SharedFailureBrake {

    private record Failure(Instant at, String slot) {
    }

    private final SelfHealProperties.Brakes settings;
    private final Deque<Failure> recent = new ArrayDeque<>();
    private boolean engaged;
    private Instant engagedAt;
    private Instant belowSince;
    private String reason = "";

    public SharedFailureBrake(SelfHealProperties.Brakes settings) {
        this.settings = settings;
    }

    /**
     * Records a replica turning failed or degraded.
     *
     * @return true when this failure switched the brake on
     */
    public synchronized boolean onBroken(String slot, Instant now, int totalReplicas) {
        recent.addLast(new Failure(now, slot));
        trim(now);
        Set<String> distinct = new HashSet<>();
        for (Failure f : recent) {
            distinct.add(f.slot());
        }
        int affected = distinct.size();
        if (!engaged && affected >= settings.getSharedMinReplicas()
                && affected > settings.getSharedFraction() * totalReplicas) {
            engaged = true;
            engagedAt = now;
            belowSince = null;
            reason = affected + " of " + totalReplicas + " replicas failed within " + settings.getSharedWindowSeconds()
                    + " s; a shared cause is suspected (database, network, traffic or the server)";
            return true;
        }
        return false;
    }

    /**
     * Called every second with the number of replicas broken right now.
     *
     * @return true when the brake released during this call
     */
    public synchronized boolean tick(Instant now, int brokenNow, int totalReplicas) {
        trim(now);
        if (!engaged) {
            return false;
        }
        if (brokenNow <= settings.getSharedFraction() * totalReplicas) {
            if (belowSince == null) {
                belowSince = now;
            } else if (!now.isBefore(belowSince.plusSeconds(settings.getSharedReleaseSeconds()))) {
                release();
                return true;
            }
        } else {
            belowSince = null;
        }
        return false;
    }

    /** A person confirmed the shared cause is fixed. */
    public synchronized void resume() {
        release();
    }

    public synchronized boolean engaged() {
        return engaged;
    }

    public synchronized Instant engagedAt() {
        return engagedAt;
    }

    public synchronized String reason() {
        return engaged ? reason : "";
    }

    private void release() {
        engaged = false;
        engagedAt = null;
        belowSince = null;
        recent.clear();
        reason = "";
    }

    private void trim(Instant now) {
        Instant cutoff = now.minus(Duration.ofSeconds(settings.getSharedWindowSeconds()));
        while (!recent.isEmpty() && recent.peekFirst().at().isBefore(cutoff)) {
            recent.pollFirst();
        }
    }
}
