package com.selfheal.orchestrator.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One compose service and its replicas.
 *
 * <p>Same threading rule as {@link Replica}: changed only by the engine thread under the
 * registry's lock; read through {@link #snapshot()}.
 */
public final class ServiceGroup {

    private final String name;
    private final Map<String, Replica> replicas = new TreeMap<>();

    private ServiceSpec spec;
    private List<String> labelErrors = List.of();
    private List<String> blockingFindings = List.of();
    private String labelFingerprint = "";

    private String currentImageId;
    private String currentVersion;
    private String previousImageId;
    private String previousVersion;
    private Instant deployingSince;
    private long deploymentRecordId = -1;

    public ServiceGroup(String name) {
        this.name = name;
    }

    public String name() { return name; }
    public ServiceSpec spec() { return spec; }
    public void spec(ServiceSpec value) { spec = value; }
    public List<String> labelErrors() { return labelErrors; }
    public void labelErrors(List<String> value) { labelErrors = List.copyOf(value); }
    public String labelFingerprint() { return labelFingerprint; }
    public void labelFingerprint(String value) { labelFingerprint = value; }

    /** Pre-flight errors (not warnings) that block automatic repairs until fixed. */
    public List<String> blockingFindings() { return blockingFindings; }
    public void blockingFindings(List<String> value) { blockingFindings = List.copyOf(value); }

    /**
     * Label errors or pre-flight errors put the service in observe-only: watched and
     * reported, never repaired, until they are fixed.
     */
    public boolean observeOnly() { return !labelErrors.isEmpty() || !blockingFindings.isEmpty(); }

    public Map<String, Replica> replicas() { return replicas; }
    public Collection<Replica> replicaList() { return replicas.values(); }

    public String currentImageId() { return currentImageId; }
    public void currentImageId(String value) { currentImageId = value; }
    public String currentVersion() { return currentVersion; }
    public void currentVersion(String value) { currentVersion = value; }
    public String previousImageId() { return previousImageId; }
    public void previousImageId(String value) { previousImageId = value; }
    public String previousVersion() { return previousVersion; }
    public void previousVersion(String value) { previousVersion = value; }
    public Instant deployingSince() { return deployingSince; }
    public void deployingSince(Instant value) { deployingSince = value; }
    public long deploymentRecordId() { return deploymentRecordId; }
    public void deploymentRecordId(long value) { deploymentRecordId = value; }

    public boolean deploying() { return deployingSince != null; }

    /** Replicas that are meant to be running: everything except those stopped on purpose or finished. */
    public int declaredCount() {
        int count = 0;
        for (Replica r : replicas.values()) {
            if (r.state() != ReplicaState.STOPPED_BY_OPERATOR && r.state() != ReplicaState.FINISHED) {
                count++;
            }
        }
        return count;
    }

    public int countIn(ReplicaState state) {
        int count = 0;
        for (Replica r : replicas.values()) {
            if (r.state() == state) {
                count++;
            }
        }
        return count;
    }

    public ServiceView snapshot() {
        List<ReplicaView> views = new ArrayList<>();
        for (Replica r : replicas.values()) {
            views.add(r.snapshot());
        }
        return new ServiceView(name, spec, labelErrors, blockingFindings, views, currentImageId, currentVersion,
                previousImageId, previousVersion, deployingSince);
    }
}
