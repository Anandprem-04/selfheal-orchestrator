package com.selfheal.orchestrator.platform.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ContainerStats;
import com.selfheal.orchestrator.model.PlatformEvent;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading Docker's answers, using saved real-shaped answers in src/test/resources/docker. */
class DockerJsonTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode fixture(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/docker/" + name)) {
            assertNotNull(in, "missing fixture " + name);
            return mapper.readTree(in);
        }
    }

    @Test
    void inspectIsRead() throws IOException {
        ContainerInfo c = DockerJson.container(fixture("inspect-payment.json"));
        assertEquals("selfheal-payment-1", c.name());
        assertEquals("selfheal", c.project());
        assertEquals("payment", c.service());
        assertEquals(1, c.number());
        assertTrue(c.running());
        assertEquals("172.20.0.11", c.ipOn("selfheal_app"));
        assertEquals("selfheal/payment-java:1.0.0", c.imageRef());
        assertTrue(c.imageId().startsWith("sha256:"));
        assertEquals(402653184L, c.memoryLimitBytes());
        assertEquals(List.of("shop-db"), c.dependsOn());
        assertTrue(c.exposedPorts().contains(8080));
        assertFalse(c.publishesPorts());
        assertFalse(c.shellFormCommand(), "exec-form entrypoint");
        assertNotNull(c.startedAt());
    }

    @Test
    void shellFormIsSpotted() throws IOException {
        ObjectNode config = mapper.createObjectNode();
        config.putArray("Cmd").add("/bin/sh").add("-c").add("java -jar app.jar");
        assertTrue(DockerJson.isShellForm(config));
        ObjectNode exec = mapper.createObjectNode();
        exec.putArray("Cmd").add("java").add("-jar").add("app.jar");
        assertFalse(DockerJson.isShellForm(exec));
    }

    @Test
    void eventIsRead() throws IOException {
        PlatformEvent e = DockerJson.event(fixture("event-die.json"));
        assertEquals(PlatformEvent.Type.DIE, e.type());
        assertEquals(137, (int) e.exitCode());
        assertEquals("selfheal-payment-1", e.name());
        assertEquals("payment", e.service());
        assertEquals(1764792012L, e.at().getEpochSecond());
        assertEquals(PlatformEvent.Type.OTHER, DockerJson.eventType("health_status: healthy"));
        assertEquals(PlatformEvent.Type.OOM, DockerJson.eventType("oom"));
    }

    @Test
    void statsAreWorkedOutLikeDockerStats() throws IOException {
        ContainerStats s = DockerJson.stats(fixture("stats.json"));
        assertEquals(20.0, s.cpuPercent(), 0.01);
        assertEquals(310.0, s.memoryMb(), 0.01);
        assertEquals(402653184L, s.memoryLimitBytes());
    }

    @Test
    void logFramesAreRemoved() {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        frame(raw, 1, "hello\n");
        frame(raw, 2, "oops\n");
        assertEquals("hello\noops\n", DockerJson.demuxLogs(raw.toByteArray()));
        assertEquals("plain\n", DockerJson.demuxLogs("plain\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void clonePlanCopiesSettingsAndUsesImageId() throws IOException {
        ContainerCloner cloner = new ContainerCloner(mapper);
        JsonNode inspect = fixture("inspect-payment.json");
        ContainerCloner.ClonePlan plan = cloner.plan(inspect);
        assertEquals(inspect.path("Image").asText(), plan.createBody().path("Image").asText(), "exact image ID (EC-37)");
        assertEquals("selfheal_app", plan.primaryNetwork());
        assertEquals(402653184L, plan.createBody().path("HostConfig").path("Memory").asLong());
        assertEquals("payment", plan.createBody().path("Labels").path("com.docker.compose.service").asText(),
                "compose labels are kept, so compose still sees the same replica (BP-09)");
        JsonNode aliases = plan.createBody().path("NetworkingConfig").path("EndpointsConfig").path("selfheal_app").path("Aliases");
        assertEquals(2, aliases.size(), "the old container's own id is not copied as an alias");
        assertTrue(plan.extraNetworks().isEmpty());
    }

    @Test
    void unsafeContainersAreNeverCloned() throws IOException {
        ContainerCloner cloner = new ContainerCloner(mapper);
        ObjectNode privileged = (ObjectNode) fixture("inspect-payment.json");
        ((ObjectNode) privileged.get("HostConfig")).put("Privileged", true);
        assertTrue(cloner.refusal(privileged).isPresent());
        assertThrows(IllegalStateException.class, () -> cloner.plan(privileged));

        ObjectNode hostMount = (ObjectNode) fixture("inspect-payment.json");
        hostMount.putArray("Mounts").addObject().put("Type", "bind").put("Source", "/var/run/docker.sock");
        assertTrue(cloner.refusal(hostMount).get().contains("docker.sock"));

        ObjectNode hostNet = (ObjectNode) fixture("inspect-payment.json");
        ((ObjectNode) hostNet.get("HostConfig")).put("NetworkMode", "host");
        assertTrue(cloner.refusal(hostNet).isPresent());
    }

    private static void frame(ByteArrayOutputStream out, int stream, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write(stream);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write((bytes.length >>> 24) & 0xff);
        out.write((bytes.length >>> 16) & 0xff);
        out.write((bytes.length >>> 8) & 0xff);
        out.write(bytes.length & 0xff);
        out.write(bytes, 0, bytes.length);
    }
}
