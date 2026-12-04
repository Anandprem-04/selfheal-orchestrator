package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.store.RecordStore;

import java.time.Clock;
import java.util.logging.Logger;

/**
 * Saves the last 50 log lines of a failed replica, masked, with its decision.
 *
 * <p>Off unless the service has the label {@code selfheal.logs.capture: "true"}.
 * Captured lines are shown escaped on the dashboard and are never emailed.
 */
public final class LogCapture {

    private static final Logger LOG = Logger.getLogger(LogCapture.class.getName());
    public static final int LINES = 50;

    private final PlatformAdapter platform;
    private final RecordStore store;
    private final Clock clock;

    public LogCapture(PlatformAdapter platform, RecordStore store, Clock clock) {
        this.platform = platform;
        this.store = store;
        this.clock = clock;
    }

    public void capture(String incidentId, String service, String slot, String containerId) {
        try {
            String raw = platform.logsTail(containerId, LINES);
            store.saveCapturedLogs(incidentId, service, slot, LogMasker.mask(raw), clock.instant());
        } catch (RuntimeException e) {
            LOG.fine(() -> "Could not capture logs of " + slot + ": " + e.getMessage());
        }
    }
}
