package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks the service's compose entry:
 * <ul>
 *   <li>PF-DEPENDS-ON-ORCHESTRATOR (ERROR, EC-29): the service waits for the orchestrator,
 *       so it could not start while the orchestrator is down.</li>
 *   <li>PF-PUBLISHED-PORT (WARNING, EC-24): a {@code ports:} entry bypasses the gateway and
 *       blocks a second replica.</li>
 *   <li>PF-CONTAINER-NAME (WARNING, EC-25): a fixed {@code container_name:} allows one
 *       replica only.</li>
 * </ul>
 */
public final class ComposeSetupRule implements PreflightRule {

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        ContainerInfo c = context.container();
        if (c == null) {
            return List.of();
        }
        String service = context.service().name();
        List<PreflightFinding> findings = new ArrayList<>();
        if (c.dependsOn().contains(context.orchestratorService())) {
            findings.add(PreflightFinding.error(service, "PF-DEPENDS-ON-ORCHESTRATOR",
                    "The service lists " + context.orchestratorService() + " under depends_on. Remove it: services "
                            + "must start and run without the orchestrator."));
        }
        if (c.publishesPorts()) {
            findings.add(PreflightFinding.warning(service, "PF-PUBLISHED-PORT",
                    "The service publishes a port on the server (ports:). Remove it: customers should only reach it "
                            + "through the gateway, and a published port blocks a second replica."));
        }
        String expectedPrefix = c.project() + "-" + c.service() + "-";
        if (!c.name().startsWith(expectedPrefix)) {
            findings.add(PreflightFinding.warning(service, "PF-CONTAINER-NAME",
                    "The container has a fixed name (" + c.name() + "). Remove container_name: so Docker can run "
                            + "more than one replica."));
        }
        return findings;
    }
}
