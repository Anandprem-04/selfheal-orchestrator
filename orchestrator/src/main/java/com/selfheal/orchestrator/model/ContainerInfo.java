package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the orchestrator needs to know about one container, independent of Docker.
 * Built by platform/docker/DockerAdapter from Docker's inspect answer.
 *
 * @param id               full container ID
 * @param name             container name without the leading slash, for example selfheal-payment-1
 * @param project          compose project (label com.docker.compose.project)
 * @param service          compose service (label com.docker.compose.service)
 * @param number           compose replica number (label com.docker.compose.container-number), 0 if absent
 * @param imageId          exact image ID (sha256:...), used for deployments and exact clones
 * @param imageRef         image name as written in compose, for example shoplite/payment:2.3.1
 * @param status           running, exited, paused, restarting, created or dead
 * @param exitCode         last exit code
 * @param oomKilled        true when the last exit was caused by the memory limit
 * @param startedAt        when the container last started, or null
 * @param ipByNetwork      IP address on each network the container is attached to
 * @param labels           all labels
 * @param exposedPorts     ports declared by the image or compose (EXPOSE / expose:)
 * @param publishesPorts   true when the container publishes a port on the host (ports:)
 * @param memoryLimitBytes memory limit, 0 when none
 * @param shellFormCommand true when the start command runs through /bin/sh -c (EC-16)
 * @param privileged       privileged mode (never cloned)
 * @param hostNetwork      host network mode (never cloned)
 * @param hostBindMounts   host folders mounted into the container (never cloned)
 * @param dependsOn        compose services this one waits for (label com.docker.compose.depends_on)
 */
public record ContainerInfo(
        String id,
        String name,
        String project,
        String service,
        int number,
        String imageId,
        String imageRef,
        String status,
        int exitCode,
        boolean oomKilled,
        Instant startedAt,
        Map<String, String> ipByNetwork,
        Map<String, String> labels,
        Set<Integer> exposedPorts,
        boolean publishesPorts,
        long memoryLimitBytes,
        boolean shellFormCommand,
        boolean privileged,
        boolean hostNetwork,
        List<String> hostBindMounts,
        List<String> dependsOn) {

    public ContainerInfo {
        ipByNetwork = Map.copyOf(ipByNetwork);
        labels = Map.copyOf(labels);
        exposedPorts = Set.copyOf(exposedPorts);
        hostBindMounts = List.copyOf(hostBindMounts);
        dependsOn = List.copyOf(dependsOn);
    }

    public boolean running() {
        return "running".equals(status);
    }

    public boolean paused() {
        return "paused".equals(status);
    }

    public String shortId() {
        return id.length() > 12 ? id.substring(0, 12) : id;
    }

    /** The IP on the given network, or on any network when that one is not found. */
    public String ipOn(String network) {
        String ip = ipByNetwork.get(network);
        if (ip != null && !ip.isEmpty()) {
            return ip;
        }
        return ipByNetwork.values().stream().filter(v -> v != null && !v.isEmpty()).findFirst().orElse(null);
    }
}
