package com.selfheal.gateway.resilience;

/**
 * The circuit breaker of one replica.
 *
 * <p>States:
 * <ul>
 *   <li><b>closed</b>: requests flow normally; failures in a row are counted.</li>
 *   <li><b>open</b>: after {@code failureThreshold} failures in a row the replica is
 *       skipped for {@code openMillis}. This happens inside the gateway, without
 *       waiting for the orchestrator (breakpoint BP-06).</li>
 *   <li><b>half-open</b>: when the open time has passed, one trial request is let
 *       through. Success closes the circuit; failure opens it again.</li>
 * </ul>
 * All methods are synchronized because many request threads share one breaker.
 */
public final class InstanceCircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long openMillis;

    private State state = State.CLOSED;
    private int failuresInRow;
    private long openedAt;
    private boolean trialInFlight;

    public InstanceCircuitBreaker(int failureThreshold, long openMillis) {
        this.failureThreshold = failureThreshold;
        this.openMillis = openMillis;
    }

    /** True when a request may be sent to this replica now. */
    public synchronized boolean allowRequest(long nowMillis) {
        switch (state) {
            case CLOSED:
                return true;
            case OPEN:
                if (nowMillis - openedAt >= openMillis) {
                    state = State.HALF_OPEN;
                    trialInFlight = true;
                    return true;
                }
                return false;
            case HALF_OPEN:
            default:
                if (!trialInFlight) {
                    trialInFlight = true;
                    return true;
                }
                return false;
        }
    }

    public synchronized void recordSuccess() {
        state = State.CLOSED;
        failuresInRow = 0;
        trialInFlight = false;
    }

    public synchronized void recordFailure(long nowMillis) {
        trialInFlight = false;
        if (state == State.HALF_OPEN) {
            open(nowMillis);
            return;
        }
        failuresInRow++;
        if (failuresInRow >= failureThreshold) {
            open(nowMillis);
        }
    }

    public synchronized State state(long nowMillis) {
        if (state == State.OPEN && nowMillis - openedAt >= openMillis) {
            return State.HALF_OPEN;
        }
        return state;
    }

    private void open(long nowMillis) {
        state = State.OPEN;
        openedAt = nowMillis;
        failuresInRow = 0;
    }
}
