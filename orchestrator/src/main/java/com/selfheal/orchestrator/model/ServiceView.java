package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.List;

/** An unchangeable copy of a {@link ServiceGroup} with copies of its replicas. */
public record ServiceView(
        String name,
        ServiceSpec spec,
        List<String> labelErrors,
        List<String> blockingFindings,
        List<ReplicaView> replicas,
        String currentImageId,
        String currentVersion,
        String previousImageId,
        String previousVersion,
        Instant deployingSince) {

    public ServiceView {
        labelErrors = List.copyOf(labelErrors);
        blockingFindings = List.copyOf(blockingFindings);
        replicas = List.copyOf(replicas);
    }

    public boolean observeOnly() {
        return !labelErrors.isEmpty() || !blockingFindings.isEmpty();
    }

    public boolean deploying() {
        return deployingSince != null;
    }
}
