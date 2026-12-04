package com.github.redebug.standalone;

import com.github.redebug.plugin.StandaloneHistory;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SpringBootIntegrationTest {
    @TempDir Path temporary;

    @Test void standaloneRecordsRealSpringRequestAndReadsAfterTargetExit() throws Exception {
        String agentJar = System.getProperty("redebug.integration.agent");
        String appJar = System.getProperty("redebug.integration.app");
        assumeTrue(agentJar != null && appJar != null, "Run :standalone:integrationTest for the real Spring Boot test");
        Path root = Files.createDirectory(temporary.resolve("recordings"));
        Path log = temporary.resolve("spring.log");
        int httpPort;
        try (ServerSocket socket = new ServerSocket(0)) { httpPort = socket.getLocalPort(); }
        int debugPort;
        try (ServerSocket socket = new ServerSocket(0)) { debugPort = socket.getLocalPort(); }
        String output = Base64.getUrlEncoder().withoutPadding().encodeToString(root.toString().getBytes(StandardCharsets.UTF_8));
        String includes = Base64.getUrlEncoder().withoutPadding().encodeToString("com.github.redebug.sample".getBytes(StandardCharsets.UTF_8));
        String methods = Base64.getUrlEncoder().withoutPadding().encodeToString("*#listFiles".getBytes(StandardCharsets.UTF_8));
        String excluded = Base64.getUrlEncoder().withoutPadding().encodeToString("*#buildDemoResult".getBytes(StandardCharsets.UTF_8));
        String options = "output64=" + output + ";include64=" + includes + ";includeMethods64=" + methods + ";excludeMethods64=" + excluded + ";port=0;token=integration-secret;startupMode=lazy";
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + debugPort,
            "-javaagent:" + agentJar + "=" + options, "-jar", appJar, "--server.port=" + httpPort)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
            LocalTargets.Target target = null;
            while (System.nanoTime() < deadline && process.isAlive()) {
                var targets = LocalTargets.discover(root);
                if (!targets.isEmpty()) {
                    try {
                        HttpRequest ping = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/ping")).timeout(Duration.ofSeconds(1)).GET().build();
                        if (http.send(ping, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) { target = targets.get(0); break; }
                    } catch (Exception unavailable) { /* Startup is still in progress. */ }
                }
                Thread.sleep(200);
            }
            assertNotNull(target, () -> "Spring Boot did not become ready: " + readLog(log));
            assertTrue(JavaProcesses.discover(LocalTargets.discover(root)).stream().anyMatch(jvm -> jvm.pid() == process.pid() && jvm.agentRegistered() && jvm.springBoot().equals("probable")));
            AgentClient agent = new AgentClient();
            var desktopParams = new com.google.gson.JsonObject(); desktopParams.addProperty("directory", root.toString());
            desktopParams.addProperty("instance", target.instance()); desktopParams.addProperty("token", "integration-secret");
            assertEquals("idle", ((com.google.gson.JsonObject) DesktopBridge.dispatch("status", desktopParams)).get("state").getAsString());
            var status = agent.send(target, "integration-secret", "status");
            assertEquals("idle", status.get("state").getAsString());
            assertTrue(status.getAsJsonObject("jvmMetrics").get("heapUsedBytes").getAsLong() > 0);
            assertTrue(status.getAsJsonObject("jvmMetrics").get("threadCount").getAsInt() > 0);
            McpServer monitoring = new McpServer(root, "integration-secret");
            monitoring.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            String monitorRequest = "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"get_target_status\",\"arguments\":{\"instanceId\":\"" + target.instance() + "\"}}}";
            assertFalse(monitoring.handle(monitorRequest).getAsJsonObject("result").get("isError").getAsBoolean());
            McpServer codingAgent = new McpServer(root, "integration-secret", true);
            codingAgent.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var probeArgs = new com.google.gson.JsonObject(); probeArgs.addProperty("instanceId", target.instance());
            probeArgs.addProperty("className", "com.github.redebug.sample.service.FileListService"); probeArgs.addProperty("methodName", "normalize");
            probeArgs.addProperty("line", -1); probeArgs.addProperty("hits", 3); probeArgs.addProperty("seconds", 60);
            var captureArgs = new com.google.gson.JsonObject(); captureArgs.addProperty("instanceId", target.instance());
            assertTrue(mcpTool(codingAgent, "arm_next_request", captureArgs).get("isError").getAsBoolean());
            captureArgs.addProperty("method", "POST"); captureArgs.addProperty("path", "/filelist");
            captureArgs.addProperty("header", "X-Test-Trace"); captureArgs.addProperty("value", "expected");
            assertFalse(mcpTool(codingAgent, "arm_next_request", captureArgs).get("isError").getAsBoolean());
            assertFalse(mcpTool(codingAgent, "install_snapshot_probe", probeArgs).get("isError").getAsBoolean());
            assertTrue(agent.send(target, "integration-secret", "status").getAsJsonObject("snapshotProbe").get("active").getAsBoolean());
            var forbiddenProbe = probeArgs.deepCopy(); forbiddenProbe.addProperty("methodName", "buildDemoResult");
            assertTrue(mcpTool(codingAgent, "install_snapshot_probe", forbiddenProbe).get("isError").getAsBoolean());
            HttpRequest ignored = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/ping")).GET().build();
            assertEquals(200, http.send(ignored, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals("armed", agent.send(target, "integration-secret", "status").get("state").getAsString());
            HttpRequest wrongHeader = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/filelist"))
                .header("Content-Type", "application/json").header("X-Test-Trace", "wrong").POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"/tmp/demo\"}")).build();
            assertEquals(200, http.send(wrongHeader, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals("armed", agent.send(target, "integration-secret", "status").get("state").getAsString());
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/filelist"))
                .header("Content-Type", "application/json").header("X-Test-Trace", "expected").POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"/tmp/demo\"}")).build();
            var debugArgs = new com.google.gson.JsonObject(); debugArgs.addProperty("directory", root.toString()); debugArgs.addProperty("port", debugPort);
            DesktopBridge.dispatch("live-connect", debugArgs);
            debugArgs.addProperty("className", "com.github.redebug.sample.service.FileListService"); debugArgs.addProperty("line", 16);
            var configured = (LiveDebugger.Status) DesktopBridge.dispatch("live-breakpoint", debugArgs);
            assertTrue(configured.breakpoints() > 0, configured.message());
            var response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            LiveDebugger.Status paused; deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            do { paused = (LiveDebugger.Status) DesktopBridge.dispatch("live-status", debugArgs); if (paused.state().equals("suspended")) break; Thread.sleep(50); } while (System.nanoTime() < deadline);
            assertEquals("suspended", paused.state(), paused.message());
            assertEquals("normalize", paused.frames().get(0).method());
            assertTrue(paused.variables().stream().anyMatch(variable -> variable.name().equals("path") && variable.value().contains("/tmp/demo")));
            debugArgs.addProperty("mode", "continue"); DesktopBridge.dispatch("live-resume", debugArgs);
            assertEquals(200, response.get(10, TimeUnit.SECONDS).statusCode());
            DesktopBridge.dispatch("live-disconnect", debugArgs);
            Path recording = null;
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                try (var entries = Files.list(root)) { recording = entries.filter(p -> !p.getFileName().toString().startsWith(".") && Files.isRegularFile(p.resolve("recording.json"))).findFirst().orElse(null); }
                if (recording != null) break;
                Thread.sleep(100);
            }
            assertNotNull(recording, () -> "No recording was published: " + readLog(log));
            var probeStatus = agent.send(target, "integration-secret", "status").getAsJsonObject("snapshotProbe");
            assertEquals(3, probeStatus.get("hits").getAsInt());
            assertFalse(probeStatus.get("active").getAsBoolean());
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            do {
                probeStatus = agent.send(target, "integration-secret", "status").getAsJsonObject("snapshotProbe");
                if ("restored".equals(probeStatus.get("dynamicCleanup").getAsString())) break;
                Thread.sleep(50);
            } while (System.nanoTime() < deadline);
            assertEquals("restored", probeStatus.get("dynamicCleanup").getAsString(), probeStatus.toString());
            if (Boolean.getBoolean("redebug.integration.ssh")) verifyOverSsh(root, target, recording, debugPort);
            RecordingDownloader downloader = new RecordingDownloader();
            var available = downloader.list(target, "integration-secret");
            assertEquals(1, available.size());
            Path downloaded = downloader.download(target, "integration-secret", available.get(0), temporary.resolve("downloaded"));
            assertEquals(Files.readString(recording.resolve("recording.json")), Files.readString(downloaded.resolve("recording.json")));
            LocalTargets.Target selectedTarget = target;
            assertThrows(java.io.IOException.class, () -> downloader.download(selectedTarget, "integration-secret", available.get(0), temporary.resolve("downloaded")));
            // Install an expiring probe without matching requests; expiration must restore instrumentation without clearing the filter.
            probeArgs.addProperty("hits", 100); probeArgs.addProperty("seconds", 1);
            assertFalse(mcpTool(codingAgent, "install_snapshot_probe", probeArgs).get("isError").getAsBoolean());
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            do {
                probeStatus = agent.send(target, "integration-secret", "status").getAsJsonObject("snapshotProbe");
                if (!probeStatus.get("active").getAsBoolean() && "restored".equals(probeStatus.get("dynamicCleanup").getAsString())) break;
                Thread.sleep(50);
            } while (System.nanoTime() < deadline);
            assertFalse(probeStatus.get("active").getAsBoolean());
            assertEquals("restored", probeStatus.get("dynamicCleanup").getAsString(), probeStatus.toString());
            agent.capture(target, "integration-secret", "arm", new CaptureFilter("POST", "/filelist", "", ""));
            assertEquals(200, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            Path inactive = null; deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                try (var entries = Files.list(root)) {
                    Path firstRecording = recording;
                    inactive = entries.filter(p -> !p.getFileName().toString().startsWith(".") && !p.equals(firstRecording) && Files.isRegularFile(p.resolve("recording.json"))).findFirst().orElse(null);
                }
                if (inactive != null) break; Thread.sleep(100);
            }
            assertNotNull(inactive, "No recording after automatic probe cleanup");
            var inactiveHistory = StandaloneHistory.open(inactive);
            assertTrue(inactiveHistory.calls().stream().anyMatch(call -> call.method().equals("listFiles")));
            assertFalse(inactiveHistory.calls().stream().anyMatch(call -> call.method().equals("normalize")), "Expired dynamic method must be restored");
            assertEquals(0, inactiveHistory.snapshotCount(), "Expired probe remains inactive until explicitly cleared");
            var clearArgs = new com.google.gson.JsonObject(); clearArgs.addProperty("instanceId", target.instance());
            assertFalse(mcpTool(codingAgent, "clear_snapshot_probe", clearArgs).get("isError").getAsBoolean());
            agent.capture(target, "integration-secret", "arm", new CaptureFilter("POST", "/filelist", "", ""));
            assertEquals(200, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            Path second = null; deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                try (var entries = Files.list(root)) {
                    Path firstRecording = recording, inactiveRecording = inactive;
                    second = entries.filter(p -> !p.getFileName().toString().startsWith(".") && !p.equals(firstRecording) && !p.equals(inactiveRecording) && Files.isRegularFile(p.resolve("recording.json"))).findFirst().orElse(null);
                }
                if (second != null) break;
                Thread.sleep(100);
            }
            assertNotNull(second, "No recording after probe removal");
            var restored = StandaloneHistory.open(second);
            assertTrue(restored.calls().stream().anyMatch(call -> call.method().equals("listFiles")));
            assertFalse(restored.calls().stream().anyMatch(call -> call.method().equals("normalize")), "Clearing probe must restore configured method filter");
            process.destroy();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            StandaloneHistory history = StandaloneHistory.open(downloaded);
            assertTrue(history.calls().stream().anyMatch(c -> c.className().contains("FileListService")));
            assertEquals(3, history.snapshotCount());
            assertTrue(history.snapshots(0, 10).stream().allMatch(snapshot -> history.calls().stream().anyMatch(call -> call.id() == snapshot.callId() && call.method().equals("normalize"))));
            McpServer server = new McpServer(root);
            server.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}");
            server.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            String payload = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"get_snapshots\",\"arguments\":{\"recordingId\":\"" + recording.getFileName() + "\"}}}";
            var result = server.handle(payload).getAsJsonObject("result");
            assertFalse(result.get("isError").getAsBoolean());
            var data = JsonParser.parseString(result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString()).getAsJsonObject();
            assertTrue(data.get("total").getAsInt() > 0);
        } finally {
            var cleanup = new com.google.gson.JsonObject(); cleanup.addProperty("directory", root.toString());
            DesktopBridge.dispatch("live-disconnect", cleanup);
            if (process.isAlive()) { process.destroyForcibly(); process.waitFor(10, TimeUnit.SECONDS); }
        }
    }
    private void verifyOverSsh(Path recordings, LocalTargets.Target local, Path recording, int debugPort) throws Exception {
        Path fixture = Files.createDirectory(temporary.resolve("ssh"));
        Path hostKey = fixture.resolve("host"), clientKey = fixture.resolve("client");
        runChecked("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", hostKey.toString());
        runChecked("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", clientKey.toString());
        Path authorized = fixture.resolve("authorized_keys"); Files.writeString(authorized, Files.readString(fixture.resolve("client.pub")));
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Path knownHosts = fixture.resolve("known_hosts");
        Files.writeString(knownHosts, "[127.0.0.1]:" + port + " " + Files.readString(fixture.resolve("host.pub")));
        Path clientConfig = fixture.resolve("ssh_config");
        Files.writeString(clientConfig, "Host 127.0.0.1\n  UserKnownHostsFile " + knownHosts + "\n  IdentityFile " + clientKey + "\n  IdentitiesOnly yes\n");
        Path config = fixture.resolve("sshd_config"), log = fixture.resolve("sshd.log");
        Files.writeString(config, "Port " + port + "\nListenAddress 127.0.0.1\nHostKey " + hostKey + "\nPidFile " + fixture.resolve("pid")
            + "\nAuthorizedKeysFile " + authorized + "\nStrictModes no\nPasswordAuthentication no\nKbdInteractiveAuthentication no\nUsePAM no\nAllowTcpForwarding yes\n");
        Process sshd = new ProcessBuilder("/usr/sbin/sshd", "-D", "-e", "-f", config.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10); boolean ready = false;
            while (sshd.isAlive() && System.nanoTime() < deadline) {
                try (java.net.Socket socket = new java.net.Socket()) { socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 200); ready = true; break; }
                catch (java.io.IOException unavailable) { Thread.sleep(100); }
            }
            assertTrue(ready, () -> "sshd failed: " + readLog(log));
            Path emptyKnownHosts = fixture.resolve("empty_known_hosts"); Files.writeString(emptyKnownHosts, "");
            Path untrustedConfig = fixture.resolve("untrusted_config");
            Files.writeString(untrustedConfig, "Host 127.0.0.1\n  UserKnownHostsFile " + emptyKnownHosts + "\n  IdentityFile " + clientKey + "\n  IdentitiesOnly yes\n");
            assertThrows(java.io.IOException.class, () -> RemoteDiscovery.discover("127.0.0.1", port, recordings.toString(), untrustedConfig));
            var discovered = RemoteDiscovery.discover("127.0.0.1", port, recordings.toString(), clientConfig);
            var selected = discovered.stream().filter(value -> value.instance().equals(local.instance())).findFirst().orElseThrow();
            assertEquals(local.pid(), selected.pid());
            try (SshTunnel tunnel = SshTunnel.connect("127.0.0.1", port, selected.port(), clientConfig)) {
                var remote = new LocalTargets.Target(selected.pid(), tunnel.port(), selected.instance(), "remote", "");
                assertEquals(local.instance(), new AgentClient().send(remote, "integration-secret", "status").get("instanceId").getAsString());
                var stale = new LocalTargets.Target(selected.pid(), tunnel.port(), "stale-instance", "remote", "");
                assertThrows(java.io.IOException.class, () -> new AgentClient().send(stale, "integration-secret", "status"));
                var downloader = new RecordingDownloader(); var remoteItems = downloader.list(remote, "integration-secret");
                assertEquals(1, remoteItems.size());
                Path copied = downloader.download(remote, "integration-secret", remoteItems.get(0), temporary.resolve("ssh-downloaded"));
                assertEquals(Files.readString(recording.resolve("recording.json")), Files.readString(copied.resolve("recording.json")));
                assertTrue(StandaloneHistory.open(copied).snapshotCount() > 0);
            }
            Path mcpDownloads = Files.createDirectory(temporary.resolve("mcp-downloads"));
            McpServer remoteMcp = new McpServer(mcpDownloads, "integration-secret", true, true, clientConfig);
            remoteMcp.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var discoverArgs = new com.google.gson.JsonObject(); discoverArgs.addProperty("host", "127.0.0.1"); discoverArgs.addProperty("sshPort", port); discoverArgs.addProperty("remoteDirectory", recordings.toString());
            var discoveredByMcp = mcpTool(remoteMcp, "discover_remote_agents", discoverArgs);
            assertFalse(discoveredByMcp.get("isError").getAsBoolean());
            assertTrue(discoveredByMcp.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString().contains(selected.instance()));
            var remoteDebug = new com.google.gson.JsonObject(); remoteDebug.addProperty("host", "127.0.0.1"); remoteDebug.addProperty("sshPort", port); remoteDebug.addProperty("debugPort", debugPort);
            assertFalse(mcpTool(remoteMcp, "debug_connect_remote", remoteDebug).get("isError").getAsBoolean());
            assertFalse(mcpTool(remoteMcp, "debug_status", new com.google.gson.JsonObject()).get("isError").getAsBoolean());
            assertFalse(mcpTool(remoteMcp, "debug_disconnect", new com.google.gson.JsonObject()).get("isError").getAsBoolean());
            remoteMcp.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            var remoteArgs = new com.google.gson.JsonObject(); remoteArgs.addProperty("host", "127.0.0.1");
            remoteArgs.addProperty("sshPort", port); remoteArgs.addProperty("agentPort", selected.port()); remoteArgs.addProperty("instanceId", selected.instance());
            var mcpConnect = mcpTool(remoteMcp, "connect_remote", remoteArgs);
            assertFalse(mcpConnect.get("isError").getAsBoolean());
            String mcpId = com.google.gson.JsonParser.parseString(mcpConnect.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString()).getAsJsonObject().get("instance").getAsString();
            var mcpTarget = new com.google.gson.JsonObject(); mcpTarget.addProperty("instanceId", mcpId);
            var mcpStatus = mcpTool(remoteMcp, "get_target_status", mcpTarget);
            assertFalse(mcpStatus.get("isError").getAsBoolean());
            assertTrue(mcpStatus.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString().contains(selected.instance()));
            var mcpRecordings = mcpTool(remoteMcp, "list_remote_recordings", mcpTarget);
            assertFalse(mcpRecordings.get("isError").getAsBoolean());
            assertTrue(mcpRecordings.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString().contains(recording.getFileName().toString()));
            mcpTarget.addProperty("recordingId", recording.getFileName().toString());
            assertFalse(mcpTool(remoteMcp, "download_remote_recording", mcpTarget).get("isError").getAsBoolean());
            assertEquals(Files.readString(recording.resolve("recording.json")), Files.readString(mcpDownloads.resolve(recording.getFileName()).resolve("recording.json")));
            assertTrue(StandaloneHistory.open(mcpDownloads.resolve(recording.getFileName())).snapshotCount() > 0);
            assertTrue(mcpTool(remoteMcp, "download_remote_recording", mcpTarget).get("isError").getAsBoolean());
            assertFalse(mcpTool(remoteMcp, "disconnect_remote", mcpTarget).get("isError").getAsBoolean());
            var remoteLive = DesktopBridge.connectRemoteLive("127.0.0.1", port, debugPort, clientConfig);
            assertEquals("running", remoteLive.state());
            var disconnectLive = new com.google.gson.JsonObject(); disconnectLive.addProperty("directory", recordings.toString());
            DesktopBridge.dispatch("live-disconnect", disconnectLive);
            var bridgeRemote = DesktopBridge.connectRemote("127.0.0.1", port, selected.port(), selected.instance(), "integration-secret", clientConfig);
            String sessionId = bridgeRemote.get("instance").toString();
            var args = new com.google.gson.JsonObject(); args.addProperty("directory", temporary.resolve("bridge-downloaded").toString());
            args.addProperty("instance", sessionId); args.addProperty("token", "integration-secret"); args.addProperty("recordingId", recording.getFileName().toString());
            try {
                var bridgeStatus = (com.google.gson.JsonObject) DesktopBridge.dispatch("status", args);
                assertEquals(local.instance(), bridgeStatus.get("instanceId").getAsString());
                var sessionsField = DesktopBridge.class.getDeclaredField("REMOTE"); sessionsField.setAccessible(true);
                var sessions = (java.util.Map<?, ?>) sessionsField.get(null); Object session = sessions.get(sessionId);
                var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
                try {
                    var workerThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
                    java.util.concurrent.Future<?> blocked;
                    synchronized (session) {
                        blocked = pool.submit(() -> { workerThread.set(Thread.currentThread()); return DesktopBridge.resolveTarget(recordings, sessionId); });
                        long lockDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while ((workerThread.get() == null || workerThread.get().getState() != Thread.State.BLOCKED) && System.nanoTime() < lockDeadline) Thread.sleep(10);
                        assertNotNull(workerThread.get()); assertEquals(Thread.State.BLOCKED, workerThread.get().getState());
                        var discover = pool.submit(() -> DesktopBridge.dispatch("discover", args));
                        assertNotNull(discover.get(5, TimeUnit.SECONDS), "One busy SSH session must not lock discovery");
                    }
                    blocked.get(5, TimeUnit.SECONDS);
                } finally { pool.shutdownNow(); }
                var tunnelMethod = session.getClass().getDeclaredMethod("tunnel"); tunnelMethod.setAccessible(true);
                ((SshTunnel) tunnelMethod.invoke(session)).close();
                var reconnectedStatus = (com.google.gson.JsonObject) DesktopBridge.dispatch("status", args);
                assertEquals(local.instance(), reconnectedStatus.get("instanceId").getAsString());
                var downloaded = (java.util.Map<?, ?>) DesktopBridge.dispatch("remote-download", args);
                Path bridgeRecording = temporary.resolve("bridge-downloaded").resolve(downloaded.get("recordingId").toString());
                assertTrue(StandaloneHistory.open(bridgeRecording).snapshotCount() > 0);
                args.addProperty("className", "com.github.redebug.sample.service.FileListService"); args.addProperty("methodName", "normalize");
                args.addProperty("line", -1); args.addProperty("hits", 2); args.addProperty("seconds", 30);
                assertTrue(((com.google.gson.JsonObject) DesktopBridge.dispatch("set-probe", args)).getAsJsonObject("snapshotProbe").get("enabled").getAsBoolean());
                assertFalse(((com.google.gson.JsonObject) DesktopBridge.dispatch("clear-probe", args)).getAsJsonObject("snapshotProbe").get("enabled").getAsBoolean());
            } finally { DesktopBridge.dispatch("remote-disconnect", args); }
            assertThrows(java.io.IOException.class, () -> DesktopBridge.dispatch("status", args));
        } finally { sshd.destroy(); if (!sshd.waitFor(5, TimeUnit.SECONDS)) sshd.destroyForcibly(); }
    }
    private static void runChecked(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Command timed out");
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
    private static com.google.gson.JsonObject mcpTool(McpServer server, String name, com.google.gson.JsonObject args) {
        var request = new com.google.gson.JsonObject(); request.addProperty("jsonrpc", "2.0"); request.addProperty("id", 2); request.addProperty("method", "tools/call");
        var params = new com.google.gson.JsonObject(); params.addProperty("name", name); params.add("arguments", args); request.add("params", params);
        return server.handle(request.toString()).getAsJsonObject("result");
    }
    private static String readLog(Path log) { try { return Files.readString(log); } catch (Exception e) { return e.toString(); } }
}
