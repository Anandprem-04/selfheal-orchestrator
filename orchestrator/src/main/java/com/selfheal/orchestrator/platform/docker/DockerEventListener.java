package com.selfheal.orchestrator.platform.docker;

import com.selfheal.orchestrator.model.PlatformEvent;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps the event stream open for as long as the orchestrator runs.
 *
 * <p>Docker events are how a crash is noticed within a second (a "die" event), much
 * faster than three failed health checks. When the stream breaks, for example because
 * the socket proxy restarted (BP-15), the listener reconnects with {@code since} set
 * to the last event it saw, so no event is lost, and asks the engine to compare its
 * registry with Docker again ({@code onReconnect}).
 */
public final class DockerEventListener implements Runnable {

    private static final Logger LOG = Logger.getLogger(DockerEventListener.class.getName());

    private final PlatformAdapter platform;
    private final String project;
    private final Consumer<PlatformEvent> sink;
    private final Runnable onReconnect;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile long lastEventSecond;

    public DockerEventListener(PlatformAdapter platform, String project, Consumer<PlatformEvent> sink, Runnable onReconnect) {
        this.platform = platform;
        this.project = project;
        this.sink = sink;
        this.onReconnect = onReconnect;
    }

    @Override
    public void run() {
        long backoffMs = 1000;
        boolean first = true;
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                if (!first) {
                    onReconnect.run();
                }
                first = false;
                LOG.info("Listening to Docker events for project " + project);
                platform.watchEvents(project, lastEventSecond, event -> {
                    lastEventSecond = Math.max(lastEventSecond, event.at().getEpochSecond());
                    sink.accept(event);
                }, running::get);
                backoffMs = 1000;
            } catch (PlatformException e) {
                LOG.log(Level.WARNING, "Docker event stream lost: " + e.getMessage() + ". Retrying in " + backoffMs + " ms");
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Unexpected error in the event stream", e);
            }
            if (!running.get()) {
                break;
            }
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            backoffMs = Math.min(backoffMs * 2, 15_000);
        }
    }

    public void stop() {
        running.set(false);
    }
}
