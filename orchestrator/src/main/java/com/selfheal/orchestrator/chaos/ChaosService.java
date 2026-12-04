package com.selfheal.orchestrator.chaos;

import com.selfheal.orchestrator.config.SelfHealProperties;
import com.selfheal.orchestrator.discovery.ServiceRegistry;
import com.selfheal.orchestrator.model.ReplicaView;
import com.selfheal.orchestrator.model.ServiceView;
import com.selfheal.orchestrator.platform.ActionMarkers;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.store.RecordStore;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Breaks a replica on purpose, to test and demonstrate healing (security risk SEC-08:
 * off by default, admin only, every use recorded in the audit table).
 *
 * <table>
 *   <tr><th>Kind</th><th>What it does</th><th>What the orchestrator should do</th></tr>
 *   <tr><td>crash</td><td>kills the container, as if the process crashed</td><td>failed within 1 s, repaired</td></tr>
 *   <tr><td>freeze</td><td>pauses the container: it stops answering</td><td>failed after 3 checks (~5 s), repaired</td></tr>
 *   <tr><td>unfreeze</td><td>unpauses it</td><td>healthy again</td></tr>
 *   <tr><td>stop</td><td>stops it like a person would</td><td>stopped-by-operator, not repaired (EC-40)</td></tr>
 *   <tr><td>error, slow, hang, leak, reset</td><td>asks a demo service's /fault endpoint to misbehave</td><td>degraded or failed, repaired</td></tr>
 * </table>
 * The last group only works with the demo services in services/, which have a /fault
 * endpoint protected by FAULT_TOKEN.
 */
public final class ChaosService {

    public enum Kind { CRASH, FREEZE, UNFREEZE, STOP, ERROR, SLOW, HANG, LEAK, RESET }

    private final SelfHealProperties settings;
    private final PlatformAdapter platform;
    private final ActionMarkers markers;
    private final ServiceRegistry registry;
    private final RecordStore store;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    public ChaosService(SelfHealProperties settings, PlatformAdapter platform, ActionMarkers markers,
                        ServiceRegistry registry, RecordStore store, Clock clock) {
        this.settings = settings;
        this.platform = platform;
        this.markers = markers;
        this.registry = registry;
        this.store = store;
        this.clock = clock;
    }

    public boolean enabled() {
        return settings.getChaos().isEnabled();
    }

    public static Optional<Kind> parse(String value) {
        try {
            return Optional.of(Kind.valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * @return a short description of what was done
     * @throws IllegalStateException    when chaos is switched off
     * @throws IllegalArgumentException when the replica is unknown or the fault is not supported
     */
    public String inject(Kind kind, String slot, String actor, String ip) {
        if (!enabled()) {
            throw new IllegalStateException("Chaos tests are switched off (selfheal.chaos.enabled=false)");
        }
        ReplicaView replica = registry.replicaSnapshot(slot)
                .orElseThrow(() -> new IllegalArgumentException("Unknown replica " + slot));
        String id = replica.containerId();
        String result;
        switch (kind) {
            case CRASH:
                markers.markChaosCrash(id);
                platform.kill(id);
                result = "killed " + slot + " as a simulated crash";
                break;
            case FREEZE:
                platform.pause(id);
                result = "paused " + slot + "; it no longer answers";
                break;
            case UNFREEZE:
                platform.unpause(id);
                result = "unpaused " + slot;
                break;
            case STOP:
                platform.kill(id);
                result = "stopped " + slot + " as a person would; it should not be repaired";
                break;
            default:
                result = appFault(kind, replica);
                break;
        }
        store.audit(actor, "CHAOS", slot, Map.of("kind", kind.name(), "result", result), ip, clock.instant());
        return result;
    }

    private String appFault(Kind kind, ReplicaView replica) {
        ServiceView service = registry.snapshot(replica.service())
                .orElseThrow(() -> new IllegalArgumentException("Unknown service " + replica.service()));
        if (service.spec() == null || service.spec().healthPort() == null || replica.ip() == null) {
            throw new IllegalArgumentException("This replica has no web port, so app faults are not possible");
        }
        String mode = kind.name().toLowerCase(Locale.ROOT);
        URI uri = URI.create("http://" + replica.ip() + ":" + service.spec().healthPort() + "/fault/" + mode);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(2))
                .header("X-Fault-Token", settings.getChaos().getFaultToken())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                throw new IllegalArgumentException("This service has no /fault endpoint; only the demo services support "
                        + "error, slow, hang, leak and reset");
            }
            if (response.statusCode() >= 300) {
                throw new IllegalArgumentException("The service refused the fault: HTTP " + response.statusCode()
                        + " (check FAULT_TOKEN and FAULT_INJECTION in .env)");
            }
            return "fault '" + mode + "' switched on in " + replica.slot();
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Could not reach " + replica.slot() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("Interrupted");
        }
    }
}
