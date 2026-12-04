package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.store.RecordStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Sends every alert to every notifier and records it.
 *
 * <p>The same alert kind for the same replica is sent once per dedup period (default 60
 * seconds); repeats are recorded as SUPPRESSED, so a flapping replica cannot flood the
 * dashboard or the mailbox.
 */
public final class AlertService {

    private static final Logger LOG = Logger.getLogger(AlertService.class.getName());

    private final List<Notifier> notifiers;
    private final RecordStore store;
    private final Clock clock;
    private final Duration dedup;
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();

    public AlertService(List<Notifier> notifiers, RecordStore store, Clock clock, Duration dedup) {
        this.notifiers = List.copyOf(notifiers);
        this.store = store;
        this.clock = clock;
        this.dedup = dedup;
    }

    public void raise(Alert.Level level, String kind, String service, String slot, String title, String message) {
        raise(Alert.of(level, kind, service, slot, title, message, clock.instant()));
    }

    public void raise(Alert alert) {
        String key = alert.kind() + "|" + alert.service() + "|" + alert.slot() + "|" + alert.title();
        Instant now = clock.instant();
        Instant previous = lastSent.get(key);
        if (previous != null && Duration.between(previous, now).compareTo(dedup) < 0) {
            store.saveAlert(alert, "DASHBOARD", "SUPPRESSED");
            return;
        }
        lastSent.put(key, now);
        LOG.log(alert.level() == Alert.Level.CRITICAL ? Level.WARNING : Level.INFO,
                () -> "ALERT " + alert.level() + " " + alert.kind() + ": " + alert.title());
        for (Notifier notifier : notifiers) {
            String status;
            try {
                status = notifier.deliver(alert);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Notifier " + notifier.channel() + " failed", e);
                status = "FAILED";
            }
            store.saveAlert(alert, notifier.channel(), status);
        }
        if (lastSent.size() > 10_000) {
            lastSent.entrySet().removeIf(e -> Duration.between(e.getValue(), now).compareTo(dedup) > 0);
        }
    }
}
