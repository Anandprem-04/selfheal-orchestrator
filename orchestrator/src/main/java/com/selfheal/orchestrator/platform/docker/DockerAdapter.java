package com.selfheal.orchestrator.platform.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.PlatformEvent;
import com.selfheal.orchestrator.platform.ActionMarkers;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.platform.PlatformException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * The Docker version of {@link PlatformAdapter}. Every Docker command the orchestrator
 * can send is in this class; the socket proxy allows exactly these and no others.
 *
 * <table>
 *   <tr><th>Method</th><th>Docker API call</th></tr>
 *   <tr><td>listProjectContainers</td><td>GET /containers/json, then GET /containers/{id}/json</td></tr>
 *   <tr><td>restart</td><td>POST /containers/{id}/restart</td></tr>
 *   <tr><td>start / stop / kill / pause / unpause</td><td>POST /containers/{id}/...</td></tr>
 *   <tr><td>rename</td><td>POST /containers/{id}/rename</td></tr>
 *   <tr><td>remove</td><td>DELETE /containers/{id}?force=true (volumes are kept)</td></tr>
 *   <tr><td>createClone</td><td>POST /containers/create, POST /networks/{name}/connect</td></tr>
 *   <tr><td>stats</td><td>GET /containers/{id}/stats?stream=false</td></tr>
 *   <tr><td>logsTail</td><td>GET /containers/{id}/logs</td></tr>
 *   <tr><td>watchEvents</td><td>GET /events (a stream)</td></tr>
 *   <tr><td>hostMemoryBytes</td><td>GET /info</td></tr>
 * </table>
 *
 * Before each action, the container is marked in {@link ActionMarkers}, so the events
 * the action causes are not mistaken for a crash.
 */
public class DockerAdapter implements PlatformAdapter {

    private static final Logger LOG = Logger.getLogger(DockerAdapter.class.getName());

    private final DockerApiClient api;
    private final ContainerCloner cloner;
    private final ActionMarkers markers;
    private final ObjectMapper mapper;
    private volatile long hostMemory = -1;

    public DockerAdapter(DockerApiClient api, ContainerCloner cloner, ActionMarkers markers, ObjectMapper mapper) {
        this.api = api;
        this.cloner = cloner;
        this.markers = markers;
        this.mapper = mapper;
    }

    @Override
    public List<ContainerInfo> listProjectContainers(String project) {
        String filters = DockerApiClient.encode("{\"label\":[\"com.docker.compose.project=" + project + "\"]}");
        JsonNode list = api.get("/containers/json?all=true&filters=" + filters);
        List<ContainerInfo> result = new ArrayList<>();
        for (JsonNode item : list) {
            inspect(item.path("Id").asText()).ifPresent(result::add);
        }
        return result;
    }

    @Override
    public Optional<ContainerInfo> inspect(String containerId) {
        return rawInspect(containerId).map(DockerJson::container);
    }

    @Override
    public void restart(String containerId, int stopTimeoutSeconds) {
        markers.markOwnAction(containerId);
        Optional<ContainerInfo> info = inspect(containerId);
        if (info.isPresent() && info.get().paused()) {
            api.post("/containers/" + containerId + "/unpause", null);
        }
        api.post("/containers/" + containerId + "/restart?t=" + stopTimeoutSeconds, null);
        LOG.info(() -> "Restarted container " + shortId(containerId));
    }

    @Override
    public void start(String containerId) {
        markers.markOwnAction(containerId);
        api.post("/containers/" + containerId + "/start", null);
    }

    @Override
    public void stop(String containerId, int stopTimeoutSeconds) {
        markers.markOwnAction(containerId);
        Optional<ContainerInfo> info = inspect(containerId);
        if (info.isPresent() && info.get().paused()) {
            api.post("/containers/" + containerId + "/unpause", null);
        }
        api.post("/containers/" + containerId + "/stop?t=" + stopTimeoutSeconds, null);
    }

    @Override
    public void kill(String containerId) {
        api.post("/containers/" + containerId + "/kill", null);
    }

    @Override
    public void pause(String containerId) {
        api.post("/containers/" + containerId + "/pause", null);
    }

    @Override
    public void unpause(String containerId) {
        api.post("/containers/" + containerId + "/unpause", null);
    }

    @Override
    public void rename(String containerId, String newName) {
        markers.markOwnAction(containerId);
        api.post("/containers/" + containerId + "/rename?name=" + DockerApiClient.encode(newName), null);
    }

    @Override
    public void remove(String containerId) {
        markers.markOwnAction(containerId);
        api.delete("/containers/" + containerId + "?force=true&v=false");
    }

    @Override
    public String createClone(String sourceContainerId, String newName) {
        JsonNode inspect = rawInspect(sourceContainerId)
                .orElseThrow(() -> new PlatformException("Container to clone no longer exists: " + sourceContainerId, 404, null));
        ContainerCloner.ClonePlan plan;
        try {
            plan = cloner.plan(inspect);
        } catch (IllegalStateException e) {
            throw new PlatformException(e.getMessage(), e);
        }
        JsonNode created = api.post("/containers/create?name=" + DockerApiClient.encode(newName), plan.createBody());
        String newId = created.path("Id").asText();
        if (newId.isEmpty()) {
            throw new PlatformException("Docker did not return an ID for the new container " + newName);
        }
        markers.markOwnAction(newId);
        for (Map.Entry<String, List<String>> network : plan.extraNetworks().entrySet()) {
            ObjectNode body = mapper.createObjectNode();
            body.put("Container", newId);
            ObjectNode endpoint = body.putObject("EndpointConfig");
            network.getValue().forEach(endpoint.putArray("Aliases")::add);
            api.post("/networks/" + DockerApiClient.encode(network.getKey()) + "/connect", body);
        }
        LOG.info(() -> "Created clone " + newName + " (" + shortId(newId) + ") of " + shortId(sourceContainerId));
        return newId;
    }

    @Override
    public Optional<String> cloneRefusal(String containerId) {
        return rawInspect(containerId).map(cloner::refusal).orElse(Optional.of("no longer exists"));
    }

    @Override
    public ContainerStats stats(String containerId) {
        return DockerJson.stats(api.get("/containers/" + containerId + "/stats?stream=false"));
    }

    @Override
    public long hostMemoryBytes() {
        if (hostMemory < 0) {
            hostMemory = api.get("/info").path("MemTotal").asLong(0);
        }
        return hostMemory;
    }

    @Override
    public String logsTail(String containerId, int lines) {
        byte[] raw = api.getBytes("/containers/" + containerId + "/logs?stdout=true&stderr=true&timestamps=true&tail=" + lines);
        return DockerJson.demuxLogs(raw);
    }

    @Override
    public void watchEvents(String project, long sinceEpochSeconds, Consumer<PlatformEvent> sink, BooleanSupplier keepRunning) {
        String filters = DockerApiClient.encode("{\"type\":[\"container\"],\"label\":[\"com.docker.compose.project=" + project + "\"]}");
        String path = "/events?filters=" + filters + (sinceEpochSeconds > 0 ? "&since=" + sinceEpochSeconds : "");
        api.stream(path, node -> {
            PlatformEvent event = DockerJson.event(node);
            if (event != null) {
                sink.accept(event);
            }
        }, keepRunning);
    }

    @Override
    public boolean ping() {
        try {
            api.getBytes("/_ping");
            return true;
        } catch (PlatformException e) {
            return false;
        }
    }

    private Optional<JsonNode> rawInspect(String containerId) {
        try {
            return Optional.of(api.get("/containers/" + containerId + "/json"));
        } catch (PlatformException e) {
            if (e.notFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    private static String shortId(String id) {
        return id.length() > 12 ? id.substring(0, 12) : id;
    }
}
