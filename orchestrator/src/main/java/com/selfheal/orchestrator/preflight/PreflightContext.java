package com.selfheal.orchestrator.preflight;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.HealthReading;
import com.selfheal.orchestrator.model.ServiceView;

import java.util.List;

/**
 * What the rules look at for one service.
 *
 * @param service             the service and its replicas
 * @param container           Docker's details of one of its containers, or null if none could be read
 * @param allServices         every watched service, for rules that compare services (route clash)
 * @param probe               one health check of a replica past its start-up grace, or null when
 *                            no replica is past it yet (then the health rules wait for the next round)
 * @param orchestratorService the compose service name of the orchestrator itself
 */
public record PreflightContext(ServiceView service, ContainerInfo container, List<ServiceView> allServices,
                               HealthReading probe, String orchestratorService) {
}
