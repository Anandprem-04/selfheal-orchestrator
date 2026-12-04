package com.selfheal.orchestrator.platform.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Builds the request that creates an exact clone of an existing container, and refuses
 * containers whose settings must never be copied (security risk SEC-02).
 *
 * <p>The clone uses the old container's <b>image ID</b>, not its tag, so a replaced
 * replica always runs the same version even when the tag was {@code latest} (EC-37).
 * It keeps the compose labels, so {@code docker compose ps} and the next deployment
 * still see it as the same replica (BP-09).
 */
public final class ContainerCloner {

    /** Settings copied from the old container's HostConfig to the new one. */
    private static final List<String> HOST_CONFIG_FIELDS = List.of(
            "Binds", "Mounts", "Memory", "MemorySwap", "MemoryReservation", "NanoCpus", "CpuShares", "CpuQuota",
            "CpuPeriod", "CpusetCpus", "PidsLimit", "RestartPolicy", "LogConfig", "Init", "ReadonlyRootfs", "Tmpfs",
            "SecurityOpt", "CapDrop", "Ulimits", "ExtraHosts", "Dns", "DnsOptions", "DnsSearch", "ShmSize",
            "PortBindings", "OomScoreAdj", "Sysctls", "GroupAdd");

    /** Settings copied from the old container's Config. */
    private static final List<String> CONFIG_FIELDS = List.of(
            "Env", "Cmd", "Entrypoint", "WorkingDir", "User", "Labels", "ExposedPorts", "Healthcheck",
            "StopSignal", "StopTimeout", "Tty", "OpenStdin", "Domainname");

    private final ObjectMapper mapper;

    public ContainerCloner(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** The create request and the networks to attach, ready to send to Docker. */
    public record ClonePlan(ObjectNode createBody, String primaryNetwork, Map<String, List<String>> extraNetworks) {
    }

    /** Explains why the container must not be cloned, or empty when it may be. */
    public Optional<String> refusal(JsonNode inspect) {
        JsonNode host = inspect.path("HostConfig");
        if (host.path("Privileged").asBoolean(false)) {
            return Optional.of("runs in privileged mode");
        }
        String networkMode = host.path("NetworkMode").asText("");
        if ("host".equals(networkMode) || networkMode.startsWith("container:")) {
            return Optional.of("uses the host's or another container's network (" + networkMode + ")");
        }
        if ("host".equals(host.path("PidMode").asText()) || "host".equals(host.path("IpcMode").asText())) {
            return Optional.of("shares the host's processes or memory");
        }
        if (host.path("CapAdd").isArray() && host.path("CapAdd").size() > 0) {
            return Optional.of("adds Linux capabilities " + host.path("CapAdd"));
        }
        if (host.path("Devices").isArray() && host.path("Devices").size() > 0) {
            return Optional.of("has host devices mounted");
        }
        for (JsonNode mount : inspect.path("Mounts")) {
            if ("bind".equals(mount.path("Type").asText())) {
                return Optional.of("mounts the host folder " + mount.path("Source").asText());
            }
        }
        if (inspect.path("Image").asText("").isEmpty()) {
            return Optional.of("has no image ID");
        }
        return Optional.empty();
    }

    /**
     * Builds the create request.
     *
     * @throws IllegalStateException when {@link #refusal(JsonNode)} finds a reason not to clone
     */
    public ClonePlan plan(JsonNode inspect) {
        Optional<String> refused = refusal(inspect);
        if (refused.isPresent()) {
            throw new IllegalStateException("Container may not be cloned: it " + refused.get());
        }
        JsonNode config = inspect.path("Config");
        JsonNode host = inspect.path("HostConfig");
        String oldId = inspect.path("Id").asText("");

        ObjectNode body = mapper.createObjectNode();
        body.put("Image", inspect.path("Image").asText());
        for (String field : CONFIG_FIELDS) {
            JsonNode value = config.get(field);
            if (value != null && !value.isNull()) {
                body.set(field, value.deepCopy());
            }
        }

        ObjectNode hostConfig = mapper.createObjectNode();
        for (String field : HOST_CONFIG_FIELDS) {
            JsonNode value = host.get(field);
            if (value != null && !value.isNull()) {
                hostConfig.set(field, value.deepCopy());
            }
        }

        // Networks: the one in NetworkMode is attached at create time, the others right after.
        Map<String, List<String>> aliasesByNetwork = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> networks = inspect.path("NetworkSettings").path("Networks").fields();
        while (networks.hasNext()) {
            Map.Entry<String, JsonNode> network = networks.next();
            List<String> aliases = new ArrayList<>();
            for (JsonNode alias : network.getValue().path("Aliases")) {
                String value = alias.asText();
                // Docker adds the container's own short ID as an alias; the clone gets its own
                if (!value.isEmpty() && !oldId.startsWith(value)) {
                    aliases.add(value);
                }
            }
            aliasesByNetwork.put(network.getKey(), aliases);
        }
        String primary = host.path("NetworkMode").asText("");
        if (primary.isEmpty() || "default".equals(primary) || !aliasesByNetwork.containsKey(primary)) {
            primary = aliasesByNetwork.isEmpty() ? "bridge" : aliasesByNetwork.keySet().iterator().next();
        }
        hostConfig.put("NetworkMode", primary);
        body.set("HostConfig", hostConfig);

        ObjectNode endpoint = mapper.createObjectNode();
        ArrayNode primaryAliases = endpoint.putArray("Aliases");
        aliasesByNetwork.getOrDefault(primary, List.of()).forEach(primaryAliases::add);
        ObjectNode endpoints = mapper.createObjectNode();
        endpoints.set(primary, endpoint);
        ObjectNode networking = mapper.createObjectNode();
        networking.set("EndpointsConfig", endpoints);
        body.set("NetworkingConfig", networking);

        Map<String, List<String>> extra = new LinkedHashMap<>(aliasesByNetwork);
        extra.remove(primary);
        return new ClonePlan(body, primary, extra);
    }
}
