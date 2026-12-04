package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** MCP -> project Agent discovery -> real Agent retransform -> local recording. */
public final class IdeaAgentProbeTest extends BasePlatformTestCase {
    public void testDynamicProbeRecordsAnAlreadyLoadedMethod() throws Exception {
        Path root = Files.createTempDirectory("codex-agent-probe");
        Path output = Files.createDirectory(root.resolve("recordings"));
        RecorderSettings settings = RecorderSettings.getInstance(getProject());
        String previousOutput = settings.data().outputDirectory, previousToken = settings.data().token;
        settings.data().outputDirectory = output.toString(); settings.data().token = "codex-agent-probe-test";
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String options = "output64=" + encoder.encodeToString(output.toString().getBytes(StandardCharsets.UTF_8))
            + ";include64=" + encoder.encodeToString("com.github.redebug.historyfixture.business".getBytes(StandardCharsets.UTF_8))
            + ";includeMethods64=" + encoder.encodeToString("*#never".getBytes(StandardCharsets.UTF_8))
            + ";port=0;token=codex-agent-probe-test";
        Process target = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-javaagent:" + System.getProperty("redebug.history.agentJar") + "=" + options,
            "-cp", System.getProperty("redebug.history.classpath"), "com.github.redebug.agent.CodexProbeTarget", root.resolve("trigger").toString())
            .redirectErrorStream(true).redirectOutput(root.resolve("target.log").toFile()).start();
        try (CodexMcpServer server = new CodexMcpServer(new IdeaDebugTools(getProject()))) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            JsonArray targets;
            do { targets = IdeaLiveDebugTest.call(server, "idea_agent_targets", new JsonObject()).getAsJsonArray(); if (targets.isEmpty()) Thread.sleep(20); }
            while (targets.isEmpty() && target.isAlive() && System.nanoTime() < deadline);
            assertFalse(Files.readString(root.resolve("target.log")), targets.isEmpty());
            while (!Files.exists(root.resolve("ready")) && target.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue("Target method was not loaded", Files.exists(root.resolve("ready")));
            JsonObject args = new JsonObject(); args.addProperty("instance", targets.get(0).getAsJsonObject().get("instance").getAsString());
            args.addProperty("class", "com.github.redebug.historyfixture.business.CodexProbeWork"); args.addProperty("method", "calculate");
            args.addProperty("line", -1); args.addProperty("hits", 10); args.addProperty("seconds", 30);
            IdeaLiveDebugTest.call(server, "idea_agent_install_probe", args);
            JsonObject arm = new JsonObject(); arm.add("instance", args.get("instance")); arm.addProperty("method", "POST"); arm.addProperty("path", "/probe");
            IdeaLiveDebugTest.call(server, "idea_agent_arm", arm);
            Files.writeString(root.resolve("trigger"), "go");
            Path recording = null;
            while (recording == null && System.nanoTime() < deadline) {
                try (var paths = Files.list(output)) { recording = paths.filter(path -> !path.getFileName().toString().startsWith(".") && Files.isRegularFile(path.resolve("recording.json"))).findFirst().orElse(null); }
                if (recording == null) Thread.sleep(20);
            }
            assertNotNull(Files.readString(root.resolve("target.log")), recording);
            HistorySession history = new HistorySession(new HistoryIndex(new RecordingRepository().open(recording)));
            assertTrue("Dynamic method probe produced no snapshots; log=" + Files.readString(root.resolve("target.log"))
                + "; status=" + IdeaLiveDebugTest.call(server, "idea_agent_status", instanceOnly(args)), history.index.all.size() > 0);
            JsonObject identity = new JsonObject(); identity.add("instance", args.get("instance"));
            IdeaLiveDebugTest.call(server, "idea_agent_clear_probe", identity);
            JsonObject status = IdeaLiveDebugTest.call(server, "idea_agent_status", identity).getAsJsonObject();
            assertFalse(status.toString(), status.getAsJsonObject("snapshotProbe").get("enabled").getAsBoolean());
        } finally {
            target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS);
            settings.data().outputDirectory = previousOutput; settings.data().token = previousToken;
            try (var paths = Files.walk(root)) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }
    private static JsonObject instanceOnly(JsonObject args) { JsonObject identity = new JsonObject(); identity.add("instance", args.get("instance")); return identity; }

}
