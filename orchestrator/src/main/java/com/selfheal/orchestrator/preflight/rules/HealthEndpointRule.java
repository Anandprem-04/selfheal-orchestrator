package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.List;

/**
 * Checks the health URL with one real call (http services only):
 * <ul>
 *   <li>PF-HEALTH-LOGIN (ERROR, EC-01): it answers 401 or 403, so every replica would look failed.</li>
 *   <li>PF-HEALTH-REDIRECT (ERROR, EC-02): it answers with a redirect.</li>
 *   <li>PF-HEALTH-PATH (ERROR, EC-23): it answers 404, so the path is wrong.</li>
 *   <li>PF-HEALTH-REFUSED (ERROR, EC-10): the port refuses connections, usually because
 *       the service listens on 127.0.0.1 instead of 0.0.0.0, or the port is wrong.</li>
 *   <li>PF-HEALTH-SLOW (WARNING, EC-05): it takes more than 300 ms.</li>
 * </ul>
 */
public final class HealthEndpointRule implements PreflightRule {

    static final long SLOW_MS = 300;

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        HealthReading probe = context.probe();
        if (probe == null || context.service().spec() == null) {
            return List.of();
        }
        String service = context.service().name();
        String url = context.service().spec().healthPath() + " on port " + context.service().spec().healthPort();
        int status = probe.httpStatus();
        if (status == 401 || status == 403) {
            return List.of(PreflightFinding.error(service, "PF-HEALTH-LOGIN",
                    "The health URL " + url + " asks for a login (HTTP " + status + "). Allow it without a login."));
        }
        if (status >= 300 && status < 400) {
            return List.of(PreflightFinding.error(service, "PF-HEALTH-REDIRECT",
                    "The health URL " + url + " redirects (HTTP " + status + "). It must answer directly with 2xx."));
        }
        if (status == 404) {
            return List.of(PreflightFinding.error(service, "PF-HEALTH-PATH",
                    "The health URL " + url + " does not exist (HTTP 404). Check selfheal.health.path."));
        }
        if (!probe.reachable() && probe.error() != null && probe.error().contains("refused")) {
            return List.of(PreflightFinding.error(service, "PF-HEALTH-REFUSED",
                    "Port " + context.service().spec().healthPort() + " refuses connections. The service may listen on "
                            + "127.0.0.1 instead of 0.0.0.0, or selfheal.health.port is wrong."));
        }
        if (probe.ok() && probe.responseMs() > SLOW_MS) {
            return List.of(PreflightFinding.warning(service, "PF-HEALTH-SLOW",
                    "The health URL took " + probe.responseMs() + " ms. Keep it under " + SLOW_MS
                            + " ms by not checking the database or other services in it."));
        }
        return List.of();
    }
}
