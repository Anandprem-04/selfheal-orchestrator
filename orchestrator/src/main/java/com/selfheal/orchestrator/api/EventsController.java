package com.selfheal.orchestrator.api;

import com.selfheal.orchestrator.notify.DashboardNotifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** {@code GET /api/v1/events}: a Server-Sent Events stream of alerts for the dashboard's popups. */
@RestController
public class EventsController {

    private final DashboardNotifier dashboard;

    public EventsController(DashboardNotifier dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping(path = "/api/v1/events", produces = "text/event-stream")
    public SseEmitter events() {
        return dashboard.subscribe();
    }
}
