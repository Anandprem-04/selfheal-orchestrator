package com.selfheal.orchestrator.platform;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.PlatformEvent;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Everything the orchestrator asks of the platform that runs the containers.
 *
 * <p>Nothing outside the {@code platform} package knows it is talking to Docker
 * (architecture Part 12.2). A future {@code KubernetesAdapter} or an
 * {@code AgentAdapter} for several servers implements this same interface.
 *
 * <p>Every method throws {@link PlatformException} when the platform cannot be reached.
 */
public interface PlatformAdapter {

    /** Every container of the compose project, running or not. */
    List<ContainerInfo> listProjectContainers(String project);

    /** One container in detail, or empty when it no longer exists. */
    Optional<ContainerInfo> inspect(String containerId);

    /** Restarts a container; a paused container is unpaused first. */
    void restart(String containerId, int stopTimeoutSeconds);

    void start(String containerId);

    void stop(String containerId, int stopTimeoutSeconds);

    /** Kills a container at once. Used only by chaos tests. */
    void kill(String containerId);

    void pause(String containerId);

    void unpause(String containerId);

    void rename(String containerId, String newName);

    void remove(String containerId);

    /**
     * Creates an exact clone of an existing container under a new name, on the same
     * networks, from the same image ID, without starting it.
     *
     * @return the new container's ID
     * @throws PlatformException also when the source has settings that must never be
     *                           cloned (privileged, host network, host folders: SEC-02)
     */
    String createClone(String sourceContainerId, String newName);

    /** Explains why a container may not be cloned, or empty when it may. */
    Optional<String> cloneRefusal(String containerId);

    /** One CPU and memory reading. Takes about a second, because CPU use is measured over time. */
    ContainerStats stats(String containerId);

    /** Total memory of the server, or 0 when unknown. */
    long hostMemoryBytes();

    /** The last lines a container wrote to its standard output and error. */
    String logsTail(String containerId, int lines);

    /**
     * Streams container events of the project to {@code sink} until the stream ends or
     * {@code keepRunning} returns false. The caller reconnects when this returns.
     *
     * @param sinceEpochSeconds replay events from this time, or 0 for new events only
     */
    void watchEvents(String project, long sinceEpochSeconds, Consumer<PlatformEvent> sink, BooleanSupplier keepRunning);

    /** True when the platform answers. */
    boolean ping();
}
