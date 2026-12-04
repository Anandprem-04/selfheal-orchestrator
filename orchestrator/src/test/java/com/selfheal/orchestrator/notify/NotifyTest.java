package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.Alert;
import com.selfheal.orchestrator.store.InMemoryRecordStore;
import com.selfheal.orchestrator.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Alert grouping, email limits and log masking. */
class NotifyTest {

    @Test
    void logLinesAreMasked() {
        String masked = LogMasker.mask("login user=priya@example.com password=hunter2 token: abc.def "
                + "card 4111 1111 1111 1111 phone +91 98765 43210 Authorization: Bearer eyJhbGciOi.x.y");
        assertFalse(masked.contains("priya@example.com"), masked);
        assertFalse(masked.contains("hunter2"), masked);
        assertFalse(masked.contains("abc.def"), masked);
        assertFalse(masked.contains("4111"), masked);
        assertFalse(masked.contains("98765"), masked);
        assertFalse(masked.contains("eyJhbGciOi"), masked);
        assertTrue(masked.contains("password=***"), masked);
    }

    @Test
    void oneEmailPerServicePerMinuteWithEveryAlertInIt() {
        Fixtures.MutableClock clock = new Fixtures.MutableClock(Fixtures.T0);
        List<String> sent = new ArrayList<>();
        SelfHealProperties.Notify settings = new SelfHealProperties().getNotify();
        EmailNotifier email = new EmailNotifier(settings, (from, to, subject, body) -> sent.add(subject + "\n" + body), clock);

        email.deliver(Alert.of(Alert.Level.CRITICAL, "REPLICA_FAILED", "payment", "p-1", "p-1 is failed", "crash", clock.instant()));
        email.deliver(Alert.of(Alert.Level.INFO, "RECOVERED", "payment", "p-1", "p-1 recovered", "ok", clock.instant()));
        email.flush();
        assertEquals(1, sent.size(), "both alerts in one email");
        assertTrue(sent.get(0).contains("2 alerts for payment"));
        assertTrue(sent.get(0).contains("[CRITICAL]"));

        email.deliver(Alert.of(Alert.Level.CRITICAL, "REPLICA_FAILED", "payment", "p-2", "p-2 is failed", "crash", clock.instant()));
        email.flush();
        assertEquals(1, sent.size(), "held back: less than a minute since the last email");
        clock.advanceSeconds(61);
        email.flush();
        assertEquals(2, sent.size());
    }

    @Test
    void failedEmailIsRetried() {
        Fixtures.MutableClock clock = new Fixtures.MutableClock(Fixtures.T0);
        boolean[] down = {true};
        List<String> sent = new ArrayList<>();
        EmailNotifier email = new EmailNotifier(new SelfHealProperties().getNotify(), (from, to, subject, body) -> {
            if (down[0]) {
                throw new IllegalStateException("mail server down");
            }
            sent.add(subject);
        }, clock);
        email.deliver(Alert.of(Alert.Level.WARNING, "X", "s", null, "t", "m", clock.instant()));
        email.flush();
        assertEquals(1, email.queuedCount());
        down[0] = false;
        email.flush();
        assertEquals(1, sent.size());
        assertEquals(0, email.queuedCount());
    }

    @Test
    void repeatedAlertsAreSuppressed() {
        Fixtures.MutableClock clock = new Fixtures.MutableClock(Fixtures.T0);
        InMemoryRecordStore store = new InMemoryRecordStore();
        List<Alert> delivered = new ArrayList<>();
        Notifier fake = new Notifier() {
            @Override
            public String channel() {
                return "TEST";
            }

            @Override
            public String deliver(Alert alert) {
                delivered.add(alert);
                return "SENT";
            }
        };
        AlertService alerts = new AlertService(List.of(fake), store, clock, Duration.ofSeconds(60));
        alerts.raise(Alert.Level.WARNING, "REPLICA_DEGRADED", "s", "s-1", "s-1 is degraded", "slow");
        alerts.raise(Alert.Level.WARNING, "REPLICA_DEGRADED", "s", "s-1", "s-1 is degraded", "slow");
        assertEquals(1, delivered.size());
        clock.advanceSeconds(61);
        alerts.raise(Alert.Level.WARNING, "REPLICA_DEGRADED", "s", "s-1", "s-1 is degraded", "slow");
        assertEquals(2, delivered.size());
    }
}
