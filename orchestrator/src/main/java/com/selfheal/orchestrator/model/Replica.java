package com.selfheal.orchestrator.model;

import java.time.Instant;

/**
 * One replica as the orchestrator sees it, with its latest readings and state.
 *
 * <p><b>Threading rule.</b> Fields are changed only by the engine thread
 * (core/Engine), while it holds the registry's lock. Other threads read a copy made
 * under the same lock ({@link #snapshot()}).
 *
 * <p>The <b>slot</b> is the container name, for example {@code selfheal-payment-1}.
 * It stays the same when the container restarts and when it is replaced by an exact
 * clone, so restart counts and history follow the slot, not the container ID.
 */
public final class Replica {

    private final String slot;
    private final String service;

    private String containerId;
    private int number;
    private String ip;
    private String imageId;
    private String imageRef;
    private Instant startedAt;
    private Instant graceFrom;
    private boolean running;
    private boolean paused;

    private ReplicaState state = ReplicaState.STARTING;
    private String reason = "starting";
    private Instant stateSince;
    private FailureType failureType;

    private int okInRow;
    private int failInRow;
    private int slowInRow;
    private boolean passedSinceStart;
    private HealthReading lastReading;
    private Instant lastSeenOk;
    private String version;

    private Double cpuPercent;
    private Double memoryMb;
    private long memoryLimitBytes;
    private int memoryHighInRow;
    private long windowRequests;
    private double windowErrorRatePct;

    private Instant killSeenAt;
    private boolean oomSeen;
    private String openIncidentId;

    public Replica(String slot, String service, Instant now) {
        this.slot = slot;
        this.service = service;
        this.stateSince = now;
    }

    // ------------------------------------------------------------ state changes

    /** Moves to a new state. Returns true when the state actually changed. */
    public boolean moveTo(ReplicaState next, String why, Instant now) {
        boolean changed = next != state;
        if (changed || !java.util.Objects.equals(reason, why)) {
            reason = why;
        }
        if (changed) {
            state = next;
            stateSince = now;
        }
        return changed;
    }

    /** Called on every container start: forget the previous run's readings. */
    public void resetForNewStart(Instant startedAt) {
        this.startedAt = startedAt;
        this.graceFrom = startedAt;
        this.running = true;
        this.paused = false;
        this.okInRow = 0;
        this.failInRow = 0;
        this.slowInRow = 0;
        this.passedSinceStart = false;
        this.killSeenAt = null;
        this.oomSeen = false;
        this.memoryHighInRow = 0;
    }

    /** Records one health check result and updates the counters used by the detector. */
    public void recordReading(HealthReading reading, int latencyLimitMs) {
        lastReading = reading;
        if (reading.ok()) {
            okInRow++;
            failInRow = 0;
            passedSinceStart = true;
            lastSeenOk = reading.at();
            if (reading.version() != null) {
                version = reading.version();
            }
            slowInRow = reading.responseMs() > latencyLimitMs ? slowInRow + 1 : 0;
        } else {
            failInRow++;
            okInRow = 0;
            slowInRow = 0;
        }
    }

    public ReplicaView snapshot() {
        return new ReplicaView(slot, service, containerId, number, ip, imageId, imageRef, startedAt, running, paused,
                state, reason, stateSince, failureType, okInRow, failInRow, passedSinceStart, lastReading, lastSeenOk,
                version, cpuPercent, memoryMb, memoryLimitBytes, windowRequests, windowErrorRatePct, openIncidentId);
    }

    // ------------------------------------------------------------ plain accessors

    public String slot() { return slot; }
    public String service() { return service; }
    public String containerId() { return containerId; }
    public void containerId(String value) { containerId = value; }
    public int number() { return number; }
    public void number(int value) { number = value; }
    public String ip() { return ip; }
    public void ip(String value) { ip = value; }
    public String imageId() { return imageId; }
    public void imageId(String value) { imageId = value; }
    public String imageRef() { return imageRef; }
    public void imageRef(String value) { imageRef = value; }
    public Instant startedAt() { return startedAt; }
    public void startedAt(Instant value) { startedAt = value; }
    /** When the start-up grace began: the container's start, or the moment the orchestrator first saw it. */
    public Instant graceFrom() { return graceFrom; }
    public void graceFrom(Instant value) { graceFrom = value; }
    public boolean running() { return running; }
    public void running(boolean value) { running = value; }
    public boolean paused() { return paused; }
    public void paused(boolean value) { paused = value; }
    public ReplicaState state() { return state; }
    public String reason() { return reason; }
    public Instant stateSince() { return stateSince; }
    public FailureType failureType() { return failureType; }
    public void failureType(FailureType value) { failureType = value; }
    public int okInRow() { return okInRow; }
    public int failInRow() { return failInRow; }
    public int slowInRow() { return slowInRow; }
    public boolean passedSinceStart() { return passedSinceStart; }
    public HealthReading lastReading() { return lastReading; }
    public Instant lastSeenOk() { return lastSeenOk; }
    public String version() { return version; }
    public Double cpuPercent() { return cpuPercent; }
    public void cpuPercent(Double value) { cpuPercent = value; }
    public Double memoryMb() { return memoryMb; }
    public void memoryMb(Double value) { memoryMb = value; }
    public long memoryLimitBytes() { return memoryLimitBytes; }
    public void memoryLimitBytes(long value) { memoryLimitBytes = value; }
    public int memoryHighInRow() { return memoryHighInRow; }
    public void memoryHighInRow(int value) { memoryHighInRow = value; }
    /** Gateway figures over the last window, copied here so other threads can read them. */
    public void window(long requests, double errorRatePct) {
        windowRequests = requests;
        windowErrorRatePct = Math.round(errorRatePct * 10.0) / 10.0;
    }
    public Instant killSeenAt() { return killSeenAt; }
    public void killSeenAt(Instant value) { killSeenAt = value; }
    public boolean oomSeen() { return oomSeen; }
    public void oomSeen(boolean value) { oomSeen = value; }
    public String openIncidentId() { return openIncidentId; }
    public void openIncidentId(String value) { openIncidentId = value; }
}
