package com.selfheal.orchestrator.config;

import com.selfheal.orchestrator.core.Engine;
import org.springframework.context.SmartLifecycle;

/**
 * Starts the engine when the application has started, and stops it when Docker sends the
 * stop signal. Stopping the orchestrator never stops any service (rule 1 of the design).
 */
public class EngineLifecycle implements SmartLifecycle {

    private final Engine engine;
    private volatile boolean running;

    public EngineLifecycle(Engine engine) {
        this.engine = engine;
    }

    @Override
    public void start() {
        engine.start();
        running = true;
    }

    @Override
    public void stop() {
        engine.stop();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
