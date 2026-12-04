package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.model.Alert;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Groups alerts into emails: at most one email per service per minute (default), with
 * every alert of that minute in it.
 *
 * <p>Emails name the service, the replica and the state only, with a link to the
 * dashboard; they never contain log lines or internal addresses (SEC-06, SEC-14).
 * When the mail server cannot be reached, the email is tried again on every flush for
 * up to 24 hours (BP-10). The dashboard always shows every alert, whatever happens to
 * email.
 *
 * <p>{@link #flush()} is called every 10 seconds by core/Engine.
 */
public final class EmailNotifier implements Notifier {

    private static final Logger LOG = Logger.getLogger(EmailNotifier.class.getName());
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'")
            .withZone(ZoneOffset.UTC);

    private final SelfHealProperties.Notify settings;
    private final MailTransport transport;
    private final Clock clock;
    private final Map<String, List<Alert>> queued = new LinkedHashMap<>();
    private final Map<String, Instant> lastEmail = new LinkedHashMap<>();

    public EmailNotifier(SelfHealProperties.Notify settings, MailTransport transport, Clock clock) {
        this.settings = settings;
        this.transport = transport;
        this.clock = clock;
    }

    @Override
    public String channel() {
        return "EMAIL";
    }

    @Override
    public synchronized String deliver(Alert alert) {
        if (!settings.isEmailEnabled() || transport == null) {
            return "SUPPRESSED";
        }
        queued.computeIfAbsent(groupKey(alert), k -> new ArrayList<>()).add(alert);
        return "QUEUED";
    }

    /** Sends every group whose minute has passed. Called every 10 seconds. */
    public synchronized void flush() {
        Instant now = clock.instant();
        Duration group = Duration.ofSeconds(settings.getEmailGroupSeconds());
        Duration retry = Duration.ofHours(settings.getEmailRetryHours());
        for (String key : new ArrayList<>(queued.keySet())) {
            List<Alert> alerts = queued.get(key);
            alerts.removeIf(a -> Duration.between(a.at(), now).compareTo(retry) > 0);
            if (alerts.isEmpty()) {
                queued.remove(key);
                continue;
            }
            Instant last = lastEmail.get(key);
            if (last != null && Duration.between(last, now).compareTo(group) < 0) {
                continue;
            }
            try {
                transport.send(settings.getEmailFrom(), settings.getEmailTo(), subject(key, alerts), body(alerts));
                lastEmail.put(key, now);
                queued.remove(key);
            } catch (Exception e) {
                LOG.warning(() -> "Email for " + key + " not sent (" + e.getMessage() + "); will retry");
            }
        }
    }

    /** Alerts waiting to be emailed, for tests and the status page. */
    public synchronized int queuedCount() {
        int count = 0;
        for (List<Alert> alerts : queued.values()) {
            count += alerts.size();
        }
        return count;
    }

    private static String groupKey(Alert alert) {
        return alert.service() == null ? "system" : alert.service();
    }

    private String subject(String key, List<Alert> alerts) {
        Alert worst = alerts.get(0);
        for (Alert a : alerts) {
            if (a.level().ordinal() > worst.level().ordinal()) {
                worst = a;
            }
        }
        String prefix = "[selfheal] [" + worst.level() + "] ";
        return alerts.size() == 1 ? prefix + worst.title() : prefix + alerts.size() + " alerts for " + key;
    }

    private String body(List<Alert> alerts) {
        StringBuilder sb = new StringBuilder();
        sb.append("The self-healing orchestrator raised these alerts:\n\n");
        for (Alert a : alerts) {
            sb.append("- ").append(TIME.format(a.at())).append("  ").append(a.level()).append("  ").append(a.title()).append('\n');
            if (a.message() != null && !a.message().isBlank()) {
                sb.append("  ").append(a.message().replace("\n", "\n  ")).append('\n');
            }
        }
        sb.append("\nDetails, decisions and history: ").append(settings.getDashboardUrl()).append('\n');
        sb.append("\nThis email was sent automatically. Alerts for the same service are grouped, at most one email every ")
                .append(settings.getEmailGroupSeconds()).append(" seconds.\n");
        return sb.toString();
    }
}
