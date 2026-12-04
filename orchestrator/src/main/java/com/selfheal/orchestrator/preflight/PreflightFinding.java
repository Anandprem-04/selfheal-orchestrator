package com.selfheal.orchestrator.preflight;

/**
 * One configuration problem found in a service.
 *
 * @param service the compose service
 * @param ruleId  short stable id, for example PF-HEALTH-LOGIN; matches the checklist in the docs
 * @param level   ERROR stops automatic repairs of the service; WARNING should be fixed before going live
 * @param message what is wrong and how to fix it, in plain words
 */
public record PreflightFinding(String service, String ruleId, Level level, String message) {

    public enum Level { ERROR, WARNING }

    public static PreflightFinding error(String service, String ruleId, String message) {
        return new PreflightFinding(service, ruleId, Level.ERROR, message);
    }

    public static PreflightFinding warning(String service, String ruleId, String message) {
        return new PreflightFinding(service, ruleId, Level.WARNING, message);
    }
}
