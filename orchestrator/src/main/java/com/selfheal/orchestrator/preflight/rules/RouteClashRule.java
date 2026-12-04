package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.model.ServiceView;
import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.List;

/**
 * PF-ROUTE-CLASH (ERROR, EC-27): another service already uses the same route. The
 * service whose name comes first alphabetically keeps the route; the other is reported.
 */
public final class RouteClashRule implements PreflightRule {

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        ServiceView me = context.service();
        if (me.spec() == null || !me.spec().hasRoute()) {
            return List.of();
        }
        for (ServiceView other : context.allServices()) {
            if (other.name().equals(me.name()) || other.spec() == null || !other.spec().hasRoute()) {
                continue;
            }
            if (other.spec().route().equals(me.spec().route()) && other.name().compareTo(me.name()) < 0) {
                return List.of(PreflightFinding.error(me.name(), "PF-ROUTE-CLASH",
                        "The route " + me.spec().route() + " is already used by " + other.name()
                                + ". Give each service its own selfheal.route."));
            }
        }
        return List.of();
    }
}
