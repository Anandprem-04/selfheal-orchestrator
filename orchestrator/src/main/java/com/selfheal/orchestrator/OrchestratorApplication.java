package com.selfheal.orchestrator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Starts the orchestrator: {@code java -jar orchestrator.jar}.
 *
 * <p>Spring Boot reads application.yml, then config/orchestrator.yml if present, then
 * environment variables, builds every part in config/OrchestratorConfig, and starts the
 * engine through config/EngineLifecycle once the web server is ready.
 */
@SpringBootApplication
public class OrchestratorApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrchestratorApplication.class, args);
    }
}
