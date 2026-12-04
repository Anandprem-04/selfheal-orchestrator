package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.model.Alert;

/**
 * One alert channel. Today: {@link EmailNotifier} and {@link DashboardNotifier}.
 * A Slack, WhatsApp or webhook channel is a new class implementing this interface
 * (architecture Part 12.1).
 */
public interface Notifier {

    /** The channel name stored with each alert row, for example EMAIL. */
    String channel();

    /**
     * Hands one alert to the channel. Must return quickly: slow channels queue the alert
     * and send it from their own thread.
     *
     * @return the status to record: SENT, QUEUED or FAILED
     */
    String deliver(Alert alert);
}
