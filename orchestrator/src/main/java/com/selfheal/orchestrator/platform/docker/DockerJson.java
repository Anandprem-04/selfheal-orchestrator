package com.selfheal.orchestrator.platform.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.PlatformEvent;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns Docker's JSON answers into the orchestrator's own types.
 *
 * <p>All methods are static and pure, so they are tested with saved Docker answers
 * (see DockerJsonTest) and need no running Docker.
 */
public final class DockerJson {

    private DockerJson() {
    }

    /** Reads the answer of {@code GET /containers/{id}/json}. */
    public static ContainerInfo container(JsonNode inspect) {
        JsonNode config = inspect.path("Config");
        JsonNode host = inspect.path("HostConfig");
        JsonNode state = inspect.path("State");
        Map<String, String> labels = stringMap(config.path("Labels"));

        Map<String, String> ips = new HashMap<>();
        Iterator<Map.Entry<String, JsonNode>> networks = inspect.path("NetworkSettings").path("Networks").fields();
        while (networks.hasNext()) {
            Map.Entry<String, JsonNode> network = networks.next();
            ips.put(network.getKey(), network.getValue().path("IPAddress").asText(""));
        }

        Set<Integer> exposed = new HashSet<>();
        Iterator<String> ports = config.path("ExposedPorts").fieldNames();
        while (ports.hasNext()) {
            String spec = ports.next();
            int slash = spec.indexOf('/');
            String number = slash > 0 ? spec.substring(0, slash) : spec;
            if (slash < 0 || spec.endsWith("/tcp")) {
                try {
                    exposed.add(Integer.parseInt(number));
                } catch (NumberFormatException ignored) {
                    // a port range or something unusual; not needed for checks
                }
            }
        }

        boolean publishes = false;
        JsonNode bindings = host.path("PortBindings");
        Iterator<Map.Entry<String, JsonNode>> it = bindings.fields();
        while (it.hasNext()) {
            JsonNode list = it.next().getValue();
            if (list != null && list.isArray() && list.size() > 0) {
                publishes = true;
            }
        }

        List<String> hostBinds = new ArrayList<>();
        for (JsonNode mount : inspect.path("Mounts")) {
            if ("bind".equals(mount.path("Type").asText())) {
                hostBinds.add(mount.path("Source").asText());
            }
        }

        String status = state.path("Status").asText("unknown").toLowerCase(Locale.ROOT);
        String name = inspect.path("Name").asText("");
        if (name.startsWith("/")) {
            name = name.substring(1);
        }

        return new ContainerInfo(
                inspect.path("Id").asText(),
                name,
                labels.getOrDefault("com.docker.compose.project", ""),
                labels.getOrDefault("com.docker.compose.service", ""),
                parseInt(labels.get("com.docker.compose.container-number")),
                inspect.path("Image").asText(""),
                config.path("Image").asText(""),
                status,
                state.path("ExitCode").asInt(0),
                state.path("OOMKilled").asBoolean(false),
                instant(state.path("StartedAt").asText(null)),
                ips,
                labels,
                exposed,
                publishes,
                host.path("Memory").asLong(0),
                isShellForm(config),
                host.path("Privileged").asBoolean(false),
                "host".equals(host.path("NetworkMode").asText()),
                hostBinds,
                dependsOn(labels.get("com.docker.compose.depends_on")));
    }

    /**
     * True when the container's command runs through a shell, for example
     * {@code /bin/sh -c "java -jar app.jar"}. The shell does not pass Docker's stop
     * signal on, so requests in progress are cut off (EC-16).
     */
    static boolean isShellForm(JsonNode config) {
        List<String> command = new ArrayList<>();
        for (JsonNode part : config.path("Entrypoint")) {
            command.add(part.asText());
        }
        for (JsonNode part : config.path("Cmd")) {
            command.add(part.asText());
        }
        if (command.size() < 2) {
            return false;
        }
        String first = command.get(0);
        boolean shell = first.equals("/bin/sh") || first.equals("sh") || first.equals("/bin/bash") || first.equals("bash");
        return shell && command.get(1).equals("-c");
    }

    /** Reads compose's depends_on label: "db:service_healthy:false,cache:service_started:false". */
    static List<String> dependsOn(String label) {
        List<String> result = new ArrayList<>();
        if (label == null || label.isBlank()) {
            return result;
        }
        for (String part : label.split(",")) {
            String service = part.split(":")[0].trim();
            if (!service.isEmpty()) {
                result.add(service);
            }
        }
        return result;
    }

    /** Reads one line of {@code GET /events}. Returns null for events that are not about containers. */
    public static PlatformEvent event(JsonNode node) {
        if (!"container".equals(node.path("Type").asText())) {
            return null;
        }
        String action = node.path("Action").asText("");
        Map<String, String> attributes = stringMap(node.path("Actor").path("Attributes"));
        String id = node.path("Actor").path("ID").asText(node.path("id").asText(""));
        long nanos = node.path("timeNano").asLong(0);
        Instant at = nanos > 0
                ? Instant.ofEpochSecond(nanos / 1_000_000_000L, nanos % 1_000_000_000L)
                : Instant.ofEpochSecond(node.path("time").asLong(0));
        return new PlatformEvent(eventType(action), id, attributes.getOrDefault("name", ""), attributes, at);
    }

    static PlatformEvent.Type eventType(String action) {
        // Docker sends "health_status: healthy" and "exec_start: ..." with extra text after a colon
        String base = action.contains(":") ? action.substring(0, action.indexOf(':')) : action;
        switch (base) {
            case "create": return PlatformEvent.Type.CREATE;
            case "start": return PlatformEvent.Type.START;
            case "restart": return PlatformEvent.Type.RESTART;
            case "die": return PlatformEvent.Type.DIE;
            case "kill": return PlatformEvent.Type.KILL;
            case "stop": return PlatformEvent.Type.STOP;
            case "oom": return PlatformEvent.Type.OOM;
            case "destroy": return PlatformEvent.Type.DESTROY;
            case "pause": return PlatformEvent.Type.PAUSE;
            case "unpause": return PlatformEvent.Type.UNPAUSE;
            case "rename": return PlatformEvent.Type.RENAME;
            default: return PlatformEvent.Type.OTHER;
        }
    }

    /**
     * Reads {@code GET /containers/{id}/stats?stream=false}. CPU use is the change in the
     * container's CPU time divided by the change in the whole system's CPU time,
     * multiplied by the number of CPUs, as {@code docker stats} does.
     */
    public static ContainerStats stats(JsonNode node) {
        JsonNode cpu = node.path("cpu_stats");
        JsonNode pre = node.path("precpu_stats");
        double cpuDelta = cpu.path("cpu_usage").path("total_usage").asDouble(0)
                - pre.path("cpu_usage").path("total_usage").asDouble(0);
        double systemDelta = cpu.path("system_cpu_usage").asDouble(0) - pre.path("system_cpu_usage").asDouble(0);
        int cpus = cpu.path("online_cpus").asInt(0);
        if (cpus == 0) {
            cpus = Math.max(1, cpu.path("cpu_usage").path("percpu_usage").size());
        }
        double percent = systemDelta > 0 && cpuDelta > 0 ? (cpuDelta / systemDelta) * cpus * 100.0 : 0.0;

        JsonNode memory = node.path("memory_stats");
        long usage = memory.path("usage").asLong(0);
        JsonNode details = memory.path("stats");
        long cache = details.has("inactive_file") ? details.path("inactive_file").asLong(0)
                : details.path("total_inactive_file").asLong(details.path("cache").asLong(0));
        long used = Math.max(0, usage - cache);
        return new ContainerStats(Math.round(percent * 100.0) / 100.0, used, memory.path("limit").asLong(0));
    }

    /**
     * Docker sends logs of containers without a terminal in frames: one byte for the
     * stream (1 out, 2 err), three zero bytes, four bytes of length, then the text.
     * This removes the frame headers and returns plain text.
     */
    public static String demuxLogs(byte[] raw) {
        if (raw.length >= 8 && (raw[0] == 1 || raw[0] == 2) && raw[1] == 0 && raw[2] == 0 && raw[3] == 0) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int i = 0;
            while (i + 8 <= raw.length) {
                int size = ((raw[i + 4] & 0xff) << 24) | ((raw[i + 5] & 0xff) << 16) | ((raw[i + 6] & 0xff) << 8) | (raw[i + 7] & 0xff);
                int start = i + 8;
                int end = Math.min(raw.length, start + size);
                out.write(raw, start, end - start);
                i = end;
            }
            return out.toString(StandardCharsets.UTF_8);
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    static Map<String, String> stringMap(JsonNode node) {
        Map<String, String> result = new HashMap<>();
        if (node == null || !node.isObject()) {
            return result;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            result.put(field.getKey(), field.getValue().asText(""));
        }
        return result;
    }

    static Instant instant(String text) {
        if (text == null || text.isBlank() || text.startsWith("0001-01-01")) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static int parseInt(String text) {
        if (text == null) {
            return 0;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
