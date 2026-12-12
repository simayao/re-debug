package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.debugger.DebuggerManagerEx;
import com.intellij.debugger.DebugEnvironment;
import com.intellij.debugger.engine.JavaDebugProcess;
import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.configurations.RemoteConnection;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugProcessStarter;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

public final class IdeaSpringRequestDebugTest extends BasePlatformTestCase {
    public void testCorrelatedRequestPausesBeforeResponseAndPublishesRecording() throws Exception {
        Path projectRoot = Files.createDirectories(Path.of(getProject().getBasePath()));
        Path sourceRoot = Files.createTempDirectory(projectRoot, "spring-source");
        Path source = sourceRoot.resolve("com/github/redebug/sample/BrowserScenarioController.java");
        Files.createDirectories(source.getParent());
        Files.copy(Path.of(System.getProperty("redebug.spring.source")), source);
        var root = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sourceRoot);
        com.intellij.testFramework.PsiTestUtil.addSourceRoot(myFixture.getModule(), root);
        com.intellij.openapi.project.DumbService.getInstance(getProject()).completeJustSubmittedTasks();
        int httpPort;
        try (ServerSocket socket = new ServerSocket(0)) { httpPort = socket.getLocalPort(); }
        Path output = Files.createTempDirectory("redebug-spring-debug");
        String token = UUID.randomUUID().toString();
        var settings = RecorderSettings.getInstance(getProject()).data();
        String previousOutput = settings.outputDirectory, previousToken = settings.token;
        settings.outputDirectory = output.toString();
        settings.token = token;
        String options = "output64=" + encoded(output.toString()) + ";include64="
            + encoded("com.github.redebug.sample") + ";port=0;token=" + token;
        Path log = output.resolve("spring.log");
        Path debugLog = output.resolve("jdwp.log");
        Process target = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0",
            "-javaagent:" + System.getProperty("redebug.history.agentJar") + "=" + options,
            "-jar", System.getProperty("redebug.spring.sample"), "--server.port=" + httpPort)
            .redirectOutput(debugLog.toFile()).redirectError(log.toFile()).start();
        XDebugSession session = null;
        try (var mcp = new CodexMcpServer(new IdeaDebugTools(getProject()))) {
            await(() -> Files.readString(debugLog).contains("Listening for transport dt_socket at address:"));
            String port = Files.readAllLines(debugLog).stream()
                .filter(line -> line.startsWith("Listening for transport dt_socket at address:"))
                .findFirst().orElseThrow().substring("Listening for transport dt_socket at address:".length()).trim();
            var handler = new OSProcessHandler(target, "ReDebug Spring fixture");
            var javaSession = DebuggerManagerEx.getInstanceEx(getProject()).attachVirtualMachine(new DebugEnvironment() {
                public ExecutionResult createExecutionResult() { return new DefaultExecutionResult(handler); }
                public GlobalSearchScope getSearchScope() { return GlobalSearchScope.allScope(getProject()); }
                public boolean isRemote() { return true; }
                public RemoteConnection getRemoteConnection() { return new RemoteConnection(true, "127.0.0.1", port, false); }
                public long getPollTimeout() { return 10000; }
                public String getSessionName() { return "ReDebug Spring fixture"; }
            });
            session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("ReDebug Spring fixture", null,
                new XDebugProcessStarter() {
                    @Override public XDebugProcess start(XDebugSession xsession) { return JavaDebugProcess.create(xsession, javaSession); }
                });
            await(javaSession::isAttached);
            JsonObject location = new JsonObject();
            location.addProperty("file", source.toString());
            location.addProperty("line", 14);
            JsonObject breakpoint = location.deepCopy();
            breakpoint.addProperty("threadOnly", true);
            IdeaLiveDebugTest.call(mcp, "idea_debug_add_breakpoint", breakpoint);

            var virtualSource = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(source);
            assertNotNull(virtualSource);
            var document = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(virtualSource);
            assertNotNull(document);
            String sourceHash = SourceHashCache.hash(document);
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> ReplayLineBreakpoint.install(getProject(), virtualSource, 13, sourceHash));
            IdeaLiveDebugTest.call(mcp, "idea_debug_remove_breakpoint", location);
            ReplayLineBreakpoint.install(getProject(), virtualSource, 13, sourceHash);

            String baseUrl = "http://127.0.0.1:" + httpPort;
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(400)).build();
            await(() -> {
                try {
                    return client.send(HttpRequest.newBuilder(URI.create(baseUrl + "/ping"))
                        .timeout(Duration.ofSeconds(1)).build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
                } catch (java.io.IOException starting) { return false; }
            });

            String requestId = UUID.randomUUID().toString();
            var agent = IdeaLiveDebugTest.call(mcp, "idea_agent_targets", new JsonObject()).getAsJsonArray().get(0).getAsJsonObject();
            JsonObject identity = new JsonObject();
            identity.add("instance", agent.get("instance"));
            JsonObject arm = identity.deepCopy();
            arm.addProperty("method", "GET");
            arm.addProperty("path", "/redebug-scenario/api");
            arm.addProperty("requestId", requestId);
            IdeaLiveDebugTest.call(mcp, "idea_agent_arm", arm);
            var response = client.sendAsync(HttpRequest.newBuilder(URI.create(baseUrl + "/redebug-scenario/api?delay=17&fail=true"))
                .header("X-ReDebug-Request-ID", requestId).timeout(Duration.ofMinutes(5)).build(),
                HttpResponse.BodyHandlers.ofString());
            XDebugSession live = session;
            await(live::isSuspended);
            assertFalse(response.isDone());
            assertTrue(IdeaLiveDebugTest.call(mcp, "idea_agent_status", identity).getAsJsonObject()
                .getAsJsonArray("activeDebugRequestIds").contains(new JsonPrimitive(requestId)));

            var debug = IdeaLiveDebugTest.call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray().get(0).getAsJsonObject();
            JsonObject frame = new JsonObject();
            frame.add("session", debug.get("session"));
            frame.addProperty("frame", 0);
            var locals = IdeaLiveDebugTest.call(mcp, "idea_debug_frames", frame).getAsJsonObject().getAsJsonObject("variables");
            assertEquals("17", locals.get("delay").getAsString());
            var cliClients = System.getProperty("redebug.spring.clients", "").lines()
                .flatMap(value -> java.util.Arrays.stream(value.split(",")))
                .map(String::trim).filter(value -> !value.isEmpty()).toList();
            assertTrue("At most two clients can be tested", cliClients.size() <= 2);
            JsonObject resume = new JsonObject();
            resume.add("session", debug.get("session"));
            resume.addProperty("action", "resume");
            String cliResult = "";
            if (cliClients.isEmpty()) IdeaLiveDebugTest.call(mcp, "idea_debug_control", resume);
            else cliResult = verifyCliDebug(mcp, output, cliClients.get(0), requestId);
            await(response::isDone);
            assertEquals(500, response.get().statusCode());

            JsonObject lookup = new JsonObject();
            lookup.addProperty("requestId", requestId);
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_recording_list", lookup).getAsJsonArray().size() == 1);
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_debug_breakpoints", new JsonObject()).getAsJsonArray().isEmpty());

            var endpoint = AgentEndpoint.discover(output).stream()
                .filter(candidate -> candidate.pid() == target.pid()).findFirst().orElseThrow();
            var control = new AgentControlClient(settings, endpoint);
            var original = IdeaLiveDebugTest.call(mcp, "idea_recording_list", lookup).getAsJsonArray().get(0).getAsJsonObject();
            if (!cliClients.isEmpty()) assertTrue(cliResult.contains("verified-recording=" + original.get("recording").getAsString()));
            assertTrue(original.get("status").isJsonNull());
            assertEquals("200", original.get("dispatchStatus").getAsString());
            var summaryArguments = new JsonObject();
            summaryArguments.add("recording", original.get("recording"));
            var summary = IdeaLiveDebugTest.call(mcp, "idea_recording_summary", summaryArguments).getAsJsonObject();
            var failure = summary.getAsJsonArray("failures").get(0).getAsJsonObject();
            int failureLine = failure.get("line").getAsInt();
            ReplayLineBreakpoint.install(getProject(), virtualSource, failureLine - 1, sourceHash);
            String replayId = UUID.randomUUID().toString();
            control.arm("GET", "/redebug-scenario/api", "X-ReDebug-Request-ID", replayId);
            var recording = RecordingSummary.load(output.resolve(original.get("recording").getAsString()));
            var replay = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return RequestReplayer.replay(recording, baseUrl, replayId, RequestReplayer.DEBUG_REQUEST_TIMEOUT);
                } catch (Exception error) {
                    throw new java.util.concurrent.CompletionException(error);
                }
            });
            await(live::isSuspended);
            assertFalse(replay.isDone());
            var replayFrame = IdeaLiveDebugTest.call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray().get(0).getAsJsonObject();
            assertEquals(failureLine, replayFrame.get("line").getAsInt());
            String replayCliResult = "";
            if (cliClients.size() < 2) IdeaLiveDebugTest.call(mcp, "idea_debug_control", resume);
            else replayCliResult = verifyCliDebug(mcp, output, cliClients.get(1), replayId);
            await(replay::isDone);
            assertTrue(replay.get().startsWith("HTTP 500"));
            lookup.addProperty("requestId", replayId);
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_recording_list", lookup).getAsJsonArray().size() == 1);
            var replayRecording = IdeaLiveDebugTest.call(mcp, "idea_recording_list", lookup)
                .getAsJsonArray().get(0).getAsJsonObject();
            assertFalse(original.get("recording").equals(replayRecording.get("recording")));
            assertTrue(replayRecording.get("status").isJsonNull());
            if (cliClients.size() == 2)
                assertTrue(replayCliResult.contains("verified-recording=" + replayRecording.get("recording").getAsString()));
            summaryArguments.add("recording", replayRecording.get("recording"));
            var replaySummary = IdeaLiveDebugTest.call(mcp, "idea_recording_summary", summaryArguments).getAsJsonObject();
            assertEquals(failureLine, replaySummary.getAsJsonArray("failures").get(0).getAsJsonObject().get("line").getAsInt());
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_debug_breakpoints", new JsonObject()).getAsJsonArray().isEmpty());

            String unmatchedId = UUID.randomUUID().toString();
            control.arm("GET", "/ping", "X-ReDebug-Request-ID", unmatchedId);
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(baseUrl + "/ping"))
                .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals("armed", IdeaLiveDebugTest.call(mcp, "idea_agent_status", identity)
                .getAsJsonObject().get("state").getAsString());
            control.disarmAfterRequest(requestId);
            assertEquals("armed", IdeaLiveDebugTest.call(mcp, "idea_agent_status", identity)
                .getAsJsonObject().get("state").getAsString());
            control.disarmAfterRequest(unmatchedId);
            assertEquals("idle", IdeaLiveDebugTest.call(mcp, "idea_agent_status", identity)
                .getAsJsonObject().get("state").getAsString());
            lookup.addProperty("requestId", unmatchedId);
            assertEquals(0, IdeaLiveDebugTest.call(mcp, "idea_recording_list", lookup).getAsJsonArray().size());
        } finally {
            if (session != null) {
                session.stop();
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor());
            }
            target.destroyForcibly();
            target.waitFor(5, TimeUnit.SECONDS);
            settings.outputDirectory = previousOutput;
            settings.token = previousToken;
            com.intellij.testFramework.PsiTestUtil.removeSourceRoot(myFixture.getModule(), root);
        }
    }

    public void testIdeaLaunchInjectsAgentIntoSpringBoot() throws Exception {
        Path sample = Path.of(System.getProperty("redebug.spring.sample")).toAbsolutePath();
        var module = myFixture.getModule();
        Path projectRoot = Files.createDirectories(Path.of(getProject().getBasePath()));
        Path sourceRoot = Files.createTempDirectory(projectRoot, "managed-spring-source");
        Path source = sourceRoot.resolve("com/github/redebug/sample/BrowserScenarioController.java");
        Files.createDirectories(source.getParent());
        Files.copy(Path.of(System.getProperty("redebug.spring.source")), source);
        var virtualRoot = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sourceRoot);
        com.intellij.testFramework.PsiTestUtil.addSourceRoot(module, virtualRoot);
        com.intellij.testFramework.PsiTestUtil.addLibrary(module, "Spring Boot fixture",
            sample.getParent().toString(), sample.getFileName().toString());
        var sdkTable = com.intellij.openapi.projectRoots.ProjectJdkTable.getInstance();
        var sdk = com.intellij.openapi.projectRoots.JavaSdk.getInstance()
            .createJdk("ReDebug Spring fixture JDK", System.getProperty("java.home"), false);
        com.intellij.openapi.application.WriteAction.run(() -> sdkTable.addJdk(sdk));
        var runManager = com.intellij.execution.RunManager.getInstance(getProject());
        var run = runManager.createConfiguration("ReDebug managed Spring fixture",
            com.intellij.execution.application.ApplicationConfigurationType.class);
        var application = (com.intellij.execution.application.ApplicationConfiguration) run.getConfiguration();
        Path output = Files.createTempDirectory("redebug-managed-spring");
        int httpPort;
        try (ServerSocket socket = new ServerSocket(0)) { httpPort = socket.getLocalPort(); }
        application.setModule(module);
        application.setMainClassName("org.springframework.boot.loader.launch.JarLauncher");
        application.setWorkingDirectory(output.toString());
        application.setProgramParameters("--server.port=" + httpPort);
        application.setAlternativeJrePath(sdk.getName());
        application.setAlternativeJrePathEnabled(true);
        application.setBeforeRunTasks(java.util.List.of());
        runManager.addConfiguration(run);
        com.intellij.openapi.project.DumbService.getInstance(getProject()).completeJustSubmittedTasks();
        var recorder = RecorderSettings.getInstance(getProject()).data();
        String previousOutput = recorder.outputDirectory, previousPackages = recorder.includePackages;
        recorder.outputDirectory = output.toString();
        recorder.includePackages = "com.github.redebug.sample";
        var manager = (com.intellij.execution.impl.ExecutionManagerImpl) com.intellij.execution.ExecutionManager.getInstance(getProject());

        try (var mcp = new CodexMcpServer(new IdeaDebugTools(getProject()))) {
            JsonObject launch = new JsonObject();
            launch.addProperty("configuration", run.getUniqueID());
            launch.addProperty("mode", "debug");
            assertEquals("start_requested", IdeaLiveDebugTest.call(mcp, "idea_application_start", launch)
                .getAsJsonObject().get("state").getAsString());
            await(() -> !IdeaLiveDebugTest.call(mcp, "idea_application_list", new JsonObject())
                .getAsJsonObject().getAsJsonArray("processes").isEmpty());
            var process = IdeaLiveDebugTest.call(mcp, "idea_application_list", new JsonObject())
                .getAsJsonObject().getAsJsonArray("processes").get(0).getAsJsonObject();
            JsonObject readiness = new JsonObject();
            readiness.add("process", process.get("process"));
            readiness.addProperty("url", "http://127.0.0.1:" + httpPort + "/ping");
            readiness.addProperty("timeoutMs", 10000);
            var ready = IdeaLiveDebugTest.call(mcp, "idea_application_wait_for_listener", readiness).getAsJsonObject();
            assertEquals(process.get("pid"), ready.get("pid"));
            assertFalse(ready.get("instance").getAsString().isBlank());
            assertFalse(IdeaLiveDebugTest.call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray().isEmpty());
            verifyFailureReplayMenu(mcp, ready.get("instance").getAsString(), httpPort);
            JsonObject stop = new JsonObject();
            stop.add("process", process.get("process"));
            assertEquals("stop_requested", IdeaLiveDebugTest.call(mcp, "idea_application_stop", stop)
                .getAsJsonObject().get("state").getAsString());
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_application_list", new JsonObject())
                .getAsJsonObject().getAsJsonArray("processes").isEmpty());
        } finally {
            for (var descriptor : manager.getDescriptors(run::equals)) {
                var handler = descriptor.getProcessHandler();
                if (handler != null && !handler.isProcessTerminated()) handler.destroyProcess();
                if (!manager.getContentManager().removeRunContent(
                    com.intellij.execution.executors.DefaultDebugExecutor.getDebugExecutorInstance(), descriptor)) {
                    com.intellij.openapi.util.Disposer.dispose(descriptor);
                }
            }
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            recorder.outputDirectory = previousOutput;
            recorder.includePackages = previousPackages;
            com.intellij.testFramework.PsiTestUtil.removeSourceRoot(module, virtualRoot);
            runManager.removeConfiguration(run);
            com.intellij.openapi.application.WriteAction.run(() -> sdkTable.removeJdk(sdk));
            if (sdk instanceof com.intellij.openapi.Disposable resource) com.intellij.openapi.util.Disposer.dispose(resource);
        }
    }

    private void verifyFailureReplayMenu(CodexMcpServer mcp, String instance, int port) throws Exception {
        String requestId = UUID.randomUUID().toString();
        JsonObject arm = new JsonObject();
        arm.addProperty("instance", instance);
        arm.addProperty("method", "GET");
        arm.addProperty("path", "/redebug-scenario/api");
        arm.addProperty("requestId", requestId);
        IdeaLiveDebugTest.call(mcp, "idea_agent_arm", arm);
        var response = HttpClient.newHttpClient().sendAsync(HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + port + "/redebug-scenario/api?delay=17&fail=true"))
            .header("X-ReDebug-Request-ID", requestId).timeout(Duration.ofSeconds(15)).build(),
            HttpResponse.BodyHandlers.discarding());
        await(response::isDone);
        assertEquals(500, response.get().statusCode());
        await(() -> IdeaLiveDebugTest.call(mcp, "idea_recording_list", new JsonObject()).getAsJsonArray().size() == 1);

        var panel = new ReDebugToolWindowFactory.ReDebugPanel(getProject());
        var previousDialog = com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> {
            assertTrue(message, message.contains("/redebug-scenario/api"));
            return com.intellij.openapi.ui.Messages.YES;
        });
        var previousInput = com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(message -> "15");
        try {
            panel.refresh();
            await(() -> panel.history().session() != null);
            var action = java.util.Arrays.stream(panel.recordingMenu().getComponents())
                .filter(javax.swing.JMenuItem.class::isInstance).map(javax.swing.JMenuItem.class::cast)
                .filter(item -> ReDebugBundle.message("recording.debugFailure").equals(item.getText()))
                .findFirst().orElseThrow();
            action.doClick();
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            assertEquals(1, sessions.length);
            await(sessions[0]::isSuspended);
            var paused = IdeaLiveDebugTest.call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray().get(0).getAsJsonObject();
            assertEquals(15, paused.get("line").getAsInt());
            JsonObject resume = new JsonObject();
            resume.add("session", paused.get("session"));
            resume.addProperty("action", "resume");
            IdeaLiveDebugTest.call(mcp, "idea_debug_control", resume);
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_recording_list", new JsonObject()).getAsJsonArray().size() == 2);
            await(() -> IdeaLiveDebugTest.call(mcp, "idea_debug_breakpoints", new JsonObject()).getAsJsonArray().isEmpty());
        } finally {
            panel.close();
            com.intellij.openapi.ui.TestDialogManager.setTestDialog(previousDialog);
            com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(previousInput);
        }
    }

    private static String verifyCliDebug(CodexMcpServer mcp, Path output, String cli, String requestId) throws Exception {
        Path working = Files.createTempDirectory(output, ".cli-");
        Path config = Files.writeString(working.resolve("mcp.json"), mcp.claudeConfiguration());
        String prompt = "Use only these redebug_idea MCP tools. Call idea_debug_sessions to find the paused Spring fixture, "
            + "then idea_debug_frames for frame 0. Read the local variable delay. Call idea_debug_control with action resume "
            + "on that exact session. Call idea_recording_list with requestId " + requestId
            + " until the matching recording appears, retrying briefly if empty. Return verified-delay=<value> "
            + "and verified-recording=<recording field of the matching tool result> as plain text.";
        var command = switch (cli) {
            case "codex" -> java.util.List.of("codex", "exec", "--ephemeral", "--skip-git-repo-check", "--sandbox", "read-only",
                "-c", "mcp_servers.redebug_idea.url=" + new JsonPrimitive(mcp.url()),
                "-c", "mcp_servers.redebug_idea.http_headers={ Authorization = " + new JsonPrimitive("Bearer " + mcp.token()) + " }", prompt);
            case "claude" -> java.util.List.of("claude", "-p", "--no-session-persistence", "--strict-mcp-config",
                "--mcp-config", config.toString(), "--allowedTools", "mcp__redebug_idea__idea_debug_sessions",
                "mcp__redebug_idea__idea_debug_frames", "mcp__redebug_idea__idea_debug_control",
                "mcp__redebug_idea__idea_recording_list", "--", prompt);
            default -> throw new IllegalArgumentException("Unknown CLI: " + cli);
        };
        Path log = working.resolve(cli + ".log");
        Path result = working.resolve("result.txt");
        var builder = new ProcessBuilder(command).directory(working.toFile())
            .redirectError(log.toFile()).redirectOutput(result.toFile());
        if ("claude".equals(cli)) builder.environment().put("CLAUDE_CONFIG_DIR", working.resolve("claude").toString());
        var process = builder.start();
        try {
            process.getOutputStream().close();
            await(() -> !process.isAlive(), Duration.ofSeconds(120));
            assertEquals(cli + " exited unsuccessfully", 0, process.exitValue());
            String response = Files.readString(result);
            assertTrue(cli + " did not return the live frame value", response.contains("verified-delay=17"));
            return response;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(config);
        }
    }

    private static String encoded(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void await(Callable<Boolean> ready) throws Exception {
        await(ready, Duration.ofSeconds(25));
    }

    private static void await(Callable<Boolean> ready, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (ready.call()) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        fail("Timed out waiting for Spring debug fixture");
    }
}
