package com.selfheal.orchestrator.support;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.PlatformEvent;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A pretend Docker: keeps containers in a map and records every command it receives. */
public class FakePlatform implements PlatformAdapter {

    public final Map<String, ContainerInfo> containers = new LinkedHashMap<>();
    public final List<String> commands = new ArrayList<>();
    public String cloneRefusal;
    public boolean failRestart;
    public Runnable onRestart = () -> { };
    public Runnable onStart = () -> { };

    public void put(ContainerInfo c) {
        containers.put(c.id(), c);
    }

    @Override
    public List<ContainerInfo> listProjectContainers(String project) {
        return new ArrayList<>(containers.values());
    }

    @Override
    public Optional<ContainerInfo> inspect(String containerId) {
        return Optional.ofNullable(containers.get(containerId));
    }

    @Override
    public void restart(String containerId, int stopTimeoutSeconds) {
        commands.add("restart " + containerId);
        if (failRestart) {
            throw new PlatformException("restart refused");
        }
        onRestart.run();
    }

    @Override
    public void start(String containerId) {
        commands.add("start " + containerId);
        onStart.run();
    }

    @Override
    public void stop(String containerId, int stopTimeoutSeconds) {
        commands.add("stop " + containerId);
    }

    @Override
    public void kill(String containerId) {
        commands.add("kill " + containerId);
    }

    @Override
    public void pause(String containerId) {
        commands.add("pause " + containerId);
    }

    @Override
    public void unpause(String containerId) {
        commands.add("unpause " + containerId);
    }

    @Override
    public void rename(String containerId, String newName) {
        commands.add("rename " + containerId + " " + newName);
    }

    @Override
    public void remove(String containerId) {
        commands.add("remove " + containerId);
        containers.remove(containerId);
    }

    @Override
    public String createClone(String sourceContainerId, String newName) {
        commands.add("clone " + sourceContainerId + " as " + newName);
        return "clone-of-" + sourceContainerId;
    }

    @Override
    public Optional<String> cloneRefusal(String containerId) {
        return Optional.ofNullable(cloneRefusal);
    }

    @Override
    public ContainerStats stats(String containerId) {
        return new ContainerStats(10, 100L * 1024 * 1024, 512L * 1024 * 1024);
    }

    @Override
    public long hostMemoryBytes() {
        return 16L * 1024 * 1024 * 1024;
    }

    @Override
    public String logsTail(String containerId, int lines) {
        return "user=priya@example.com password=secret123\n";
    }

    @Override
    public void watchEvents(String project, long since, Consumer<PlatformEvent> sink, BooleanSupplier keepRunning) {
    }

    @Override
    public boolean ping() {
        return true;
    }
}
