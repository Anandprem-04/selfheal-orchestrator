package com.selfheal.orchestrator.notify;

import com.selfheal.orchestrator.model.Alert;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Pushes alerts to every open dashboard as they happen, using Server-Sent Events
 * ({@code GET /api/v1/events}). The dashboard shows each one as a popup.
 *
 * <p>Every 20 seconds a small keep-alive comment is sent, so proxies do not close an
 * idle connection; a closed dashboard is forgotten on the next send.
 */
public final class DashboardNotifier implements Notifier, AutoCloseable {

    private static final long EMITTER_TIMEOUT_MS = 30L * 60 * 1000;

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService keepAliveTimer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-keepalive");
        t.setDaemon(true);
        return t;
    });

    public DashboardNotifier() {
        keepAliveTimer.scheduleWithFixedDelay(this::keepAlive, 20, 20, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        keepAliveTimer.shutdownNow();
    }

    @Override
    public String channel() {
        return "DASHBOARD";
    }

    /** A new dashboard connection. */
    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(error -> emitters.remove(emitter));
        return emitter;
    }

    @Override
    public String deliver(Alert alert) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", alert.id());
        data.put("level", alert.level().name());
        data.put("kind", alert.kind());
        data.put("service", alert.service());
        data.put("replica", alert.slot());
        data.put("title", alert.title());
        data.put("message", alert.message());
        data.put("at", alert.at().toString());
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("alert").data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
            }
        }
        return "SENT";
    }

    /** Keeps idle connections open. Called every 20 seconds. */
    public void keepAlive() {
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().comment("keep-alive"));
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
            }
        }
    }

    public int connections() {
        return emitters.size();
    }
}
