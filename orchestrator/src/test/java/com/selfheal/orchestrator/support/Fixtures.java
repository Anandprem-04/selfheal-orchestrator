package com.selfheal.orchestrator.support;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.discovery.LabelReader;
import com.selfheal.orchestrator.discovery.LabelValidator;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ContainerInfo;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Ready-made objects for the tests. */
public final class Fixtures {

    /** A fixed time safely in the past, so containers "started" at T0 started before any real repair. */
    public static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private Fixtures() {
    }

    public static SelfHealProperties settings() {
        return new SelfHealProperties();
    }

    public static ServiceRegistry registry() {
        return new ServiceRegistry("selfheal", "selfheal_app", new LabelReader(30), new LabelValidator());
    }

    /** A clock the test can move forward. */
    public static final class MutableClock extends Clock {
        private Instant now;

        public MutableClock(Instant start) {
            this.now = start;
        }

        public void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        public void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    /** The labels of a normal http service. */
    public static Map<String, String> labels(String service, String route, String weight) {
        Map<String, String> labels = new HashMap<>();
        labels.put("com.docker.compose.project", "selfheal");
        labels.put("com.docker.compose.service", service);
        labels.put("selfheal.schema", "1");
        labels.put("selfheal.enabled", "true");
        labels.put("selfheal.weight", weight);
        labels.put("selfheal.check", "http");
        labels.put("selfheal.health.path", "/health");
        labels.put("selfheal.health.port", "8000");
        labels.put("selfheal.startup.grace", "20");
        if (route != null) {
            labels.put("selfheal.route", route);
        }
        return labels;
    }

    public static ContainerInfo container(String id, String service, int number, String status, int exitCode,
                                          Map<String, String> labels, String ip) {
        Map<String, String> withNumber = new HashMap<>(labels);
        withNumber.put("com.docker.compose.container-number", String.valueOf(number));
        String project = labels.getOrDefault("com.docker.compose.project", "selfheal");
        return new ContainerInfo(id, project + "-" + service + "-" + number, project, service, number,
                "sha256:image-a", "selfheal/" + service + ":1.0.0", status, exitCode, false, T0,
                Map.of("selfheal_app", ip), withNumber, Set.of(8000), false, 256L * 1024 * 1024, false, false, false,
                List.of(), List.of());
    }
}
