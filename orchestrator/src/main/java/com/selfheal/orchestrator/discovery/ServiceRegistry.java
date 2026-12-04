package com.selfheal.orchestrator.discovery;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.Replica;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceGroup;
import com.selfheal.orchestrator.model.ServiceView;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The live list of services and their replicas, built from Docker.
 *
 * <p>Docker is always the source of truth: the registry is rebuilt from Docker when
 * the orchestrator starts, kept current by events, and compared with Docker again
 * every 30 seconds.
 *
 * <p>Only containers of the orchestrator's own compose project with
 * {@code selfheal.enabled=true} are included (EC-28). Containers left over from an
 * interrupted replace (named {@code <name>-old-<number>}) are ignored here and handled
 * by recover/Reconciler.
 *
 * <p><b>Locking.</b> Every method is synchronized on the registry. The engine changes
 * replicas only while holding this lock (see {@link #lock()}), and other threads read
 * copies made by {@link #snapshot()}.
 */
public final class ServiceRegistry {

    private static final Pattern LEFTOVER = Pattern.compile(".*-old-\\d+$");

    private final String project;
    private final String appNetwork;
    private final LabelReader reader;
    private final LabelValidator validator;
    private final Map<String, ServiceGroup> groups = new TreeMap<>();
    private final Map<String, String> slotByContainer = new HashMap<>();

    public ServiceRegistry(String project, String appNetwork, LabelReader reader, LabelValidator validator) {
        this.project = project;
        this.appNetwork = appNetwork;
        this.reader = reader;
        this.validator = validator;
    }

    /** What {@link #upsert} changed. */
    public record Upsert(ServiceGroup group, Replica replica, boolean newService, boolean newReplica,
                         boolean labelsChanged, boolean containerReplaced) {
    }

    public static boolean isReplaceLeftover(String containerName) {
        return LEFTOVER.matcher(containerName).matches();
    }

    /** True when this container belongs to the watched project and asks to be watched. */
    public boolean accepts(ContainerInfo container) {
        return project.equals(container.project())
                && !container.service().isEmpty()
                && LabelReader.isEnabled(container.labels())
                && !isReplaceLeftover(container.name());
    }

    public Object lock() {
        return this;
    }

    /** Adds a container or refreshes what is known about it. */
    public synchronized Upsert upsert(ContainerInfo c, Instant now) {
        boolean newService = !groups.containsKey(c.service());
        ServiceGroup group = groups.computeIfAbsent(c.service(), ServiceGroup::new);

        Replica replica = group.replicas().get(c.name());
        boolean newReplica = replica == null;
        if (newReplica) {
            replica = new Replica(c.name(), c.service(), now);
            group.replicas().put(c.name(), replica);
            replica.startedAt(c.startedAt());
            replica.graceFrom(c.startedAt() == null || c.startedAt().isBefore(now) ? now : c.startedAt());
        }
        boolean replaced = replica.containerId() != null && !replica.containerId().equals(c.id());
        if (replaced) {
            slotByContainer.remove(replica.containerId());
        }
        replica.containerId(c.id());
        slotByContainer.put(c.id(), c.name());
        replica.number(c.number());
        String ip = c.ipOn(appNetwork);
        if (ip != null) {
            replica.ip(ip);
        }
        replica.imageId(c.imageId());
        replica.imageRef(c.imageRef());
        replica.memoryLimitBytes(c.memoryLimitBytes());
        replica.running(c.running() || c.paused());
        replica.paused(c.paused());

        String fingerprint = fingerprint(c.labels());
        boolean labelsChanged = !fingerprint.equals(group.labelFingerprint());
        if (labelsChanged || newReplica) {
            group.labelFingerprint(fingerprint);
            group.spec(reader.read(c.service(), c.labels(), c.exposedPorts()));
            group.labelErrors(validator.validate(c.labels(), c.exposedPorts(), group.replicas().size()));
        }
        return new Upsert(group, replica, newService, newReplica, labelsChanged && !newService, replaced);
    }

    /**
     * Removes a destroyed container. Nothing happens when the slot already belongs to a
     * newer container, which is the case after a replace.
     *
     * @return the removed replica, if any
     */
    public synchronized Optional<Replica> removeContainer(String containerId) {
        String slot = slotByContainer.remove(containerId);
        if (slot == null) {
            return Optional.empty();
        }
        for (ServiceGroup group : groups.values()) {
            Replica replica = group.replicas().get(slot);
            if (replica != null && containerId.equals(replica.containerId())) {
                group.replicas().remove(slot);
                if (group.replicas().isEmpty()) {
                    groups.remove(group.name());
                }
                return Optional.of(replica);
            }
        }
        return Optional.empty();
    }

    public synchronized Optional<Replica> byContainerId(String containerId) {
        String slot = slotByContainer.get(containerId);
        return slot == null ? Optional.empty() : bySlot(slot);
    }

    public synchronized Optional<Replica> bySlot(String slot) {
        for (ServiceGroup group : groups.values()) {
            Replica replica = group.replicas().get(slot);
            if (replica != null) {
                return Optional.of(replica);
            }
        }
        return Optional.empty();
    }

    public synchronized Optional<ServiceGroup> group(String name) {
        return Optional.ofNullable(groups.get(name));
    }

    /** The live groups. Only call while holding {@link #lock()}. */
    public synchronized Collection<ServiceGroup> groups() {
        return groups.values();
    }

    /** Every replica, live. Only call while holding {@link #lock()}. */
    public synchronized List<Replica> replicas() {
        List<Replica> all = new ArrayList<>();
        for (ServiceGroup group : groups.values()) {
            all.addAll(group.replicaList());
        }
        return all;
    }

    /** Container IDs currently known, used when comparing with Docker. */
    public synchronized List<String> containerIds() {
        return new ArrayList<>(slotByContainer.keySet());
    }

    public synchronized List<ServiceView> snapshot() {
        List<ServiceView> views = new ArrayList<>();
        for (ServiceGroup group : groups.values()) {
            views.add(group.snapshot());
        }
        return views;
    }

    public synchronized Optional<ServiceView> snapshot(String service) {
        ServiceGroup group = groups.get(service);
        return group == null ? Optional.empty() : Optional.of(group.snapshot());
    }

    public synchronized Optional<ReplicaView> replicaSnapshot(String slot) {
        return bySlot(slot).map(Replica::snapshot);
    }

    public synchronized int replicaCount() {
        int count = 0;
        for (ServiceGroup group : groups.values()) {
            count += group.replicas().size();
        }
        return count;
    }

    public String project() {
        return project;
    }

    public String appNetwork() {
        return appNetwork;
    }

    private static String fingerprint(Map<String, String> labels) {
        StringBuilder sb = new StringBuilder();
        for (String key : new TreeSet<>(labels.keySet())) {
            if (key.startsWith("selfheal.")) {
                sb.append(key).append('=').append(labels.get(key)).append(';');
            }
        }
        return sb.toString();
    }
}
