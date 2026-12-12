package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.*;
import com.intellij.debugger.engine.*;
import com.intellij.debugger.impl.DebuggerSession;
import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.configurations.RemoteConnection;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.xdebugger.*;
import java.nio.file.*;
import java.net.ServerSocket;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** A real child JVM attached to IDEA's Java debugger, exercised through the MCP backend. */
public final class IdeaLiveDebugTest extends BasePlatformTestCase {
    public void testPauseFramesAndResumeOnRealJavaSession() throws Exception {
        Files.createDirectories(Path.of(getProject().getBasePath()));
        Path directory = Files.createTempDirectory(Path.of(getProject().getBasePath()), "redebug-live-test");
        Path source = directory.resolve("CodexDebugTarget.java");
        Files.writeString(source, "public class CodexDebugTarget {\n public static void main(String[] args) throws Exception {\n  int marker = 42; Payload payload = new Payload();\n  while (marker == 42) {\n   marker = keep(marker);\n   Thread.sleep(25);\n  }\n }\n static int keep(int input) {\n  int result = input;\n  return result;\n }\n static class Payload { int value = 7; public String toString() { throw new AssertionError(\"must not invoke\"); } }\n}\n");
        Process compile = new ProcessBuilder(System.getProperty("redebug.live.javac"), "-g", "-d", directory.toString(), source.toString()).inheritIO().start();
        assertEquals(0, compile.waitFor());
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Process target = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:" + port, "-cp", directory.toString(), "CodexDebugTarget").redirectErrorStream(true).start();
        var root = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory);
        com.intellij.testFramework.PsiTestUtil.addSourceRoot(myFixture.getModule(), root);
        com.intellij.openapi.project.DumbService.getInstance(getProject()).completeJustSubmittedTasks();
        IdeaDebugTools tools = new IdeaDebugTools(getProject());
        CodexMcpServer mcp = new CodexMcpServer(tools);
        JsonObject breakpoint = new JsonObject(); breakpoint.addProperty("file", source.toString()); breakpoint.addProperty("line", 5);
        call(mcp, "idea_debug_add_breakpoint", breakpoint);
        XDebugSession session = null;
        try {
            String ready = new java.io.BufferedReader(new java.io.InputStreamReader(target.getInputStream())).readLine();
            assertTrue(String.valueOf(ready), ready != null && ready.contains("Listening for transport"));
            var handler = new OSProcessHandler(target, "CodexDebugTarget");
            DebuggerSession javaSession = DebuggerManagerEx.getInstanceEx(getProject()).attachVirtualMachine(new DebugEnvironment() {
                public ExecutionResult createExecutionResult() { return new DefaultExecutionResult(handler); }
                public GlobalSearchScope getSearchScope() { return GlobalSearchScope.allScope(getProject()); }
                public boolean isRemote() { return true; }
                public RemoteConnection getRemoteConnection() { return new RemoteConnection(true, "127.0.0.1", Integer.toString(port), false); }
                public long getPollTimeout() { return 10000; }
                public String getSessionName() { return "Codex live integration"; }
            });
            session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("Codex live integration", null, new XDebugProcessStarter() {
                @Override public XDebugProcess start(XDebugSession xsession) { return JavaDebugProcess.create(xsession, javaSession); }
            });
            XDebugSession live = session;
            pump(() -> javaSession.isAttached());

            pump(live::isSuspended);
            JsonArray sessions = call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray();
            assertEquals(1, sessions.size()); String id = sessions.get(0).getAsJsonObject().get("session").getAsString();
            JsonObject args = new JsonObject(); args.addProperty("session", id); args.addProperty("action", "pause");
            assertTrue(live.isSuspended());
            JsonObject frameArgs = new JsonObject(); frameArgs.addProperty("session", id); frameArgs.addProperty("frame", 0);
            JsonObject frames = call(mcp, "idea_debug_frames", frameArgs).getAsJsonObject();
            assertTrue(frames.toString(), frames.getAsJsonArray("frames").size() > 0);
            assertEquals("42", frames.getAsJsonObject("variables").get("marker").getAsString());
            assertEquals("7", frames.getAsJsonObject("variables").getAsJsonObject("payload").getAsJsonObject("fields").get("CodexDebugTarget$Payload.value").getAsString());
            JsonObject wait = new JsonObject();
            wait.addProperty("session", id);
            wait.add("afterPause", frames.get("pause"));
            wait.addProperty("timeoutMs", 0);
            assertEquals("timeout", call(mcp, "idea_debug_wait_for_pause", wait).getAsJsonObject().get("state").getAsString());
            args.addProperty("action", "step_into"); call(mcp, "idea_debug_control", args);
            wait.addProperty("timeoutMs", 5000);
            JsonObject paused = call(mcp, "idea_debug_wait_for_pause", wait).getAsJsonObject();
            assertEquals("paused", paused.get("state").getAsString());
            assertEquals(10, paused.get("line").getAsInt());
            assertFalse(frames.get("pause").equals(paused.get("pause")));
            assertEquals("42", call(mcp, "idea_debug_frames", frameArgs).getAsJsonObject().getAsJsonObject("variables").get("input").getAsString());
            args.addProperty("action", "step_over"); call(mcp, "idea_debug_control", args);
            pump(() -> live.isSuspended() && live.getCurrentPosition() != null && live.getCurrentPosition().getLine() == 10);
            args.addProperty("action", "step_out"); call(mcp, "idea_debug_control", args);
            pump(() -> live.isSuspended() && live.getCurrentPosition() != null && live.getCurrentPosition().getLine() < 6);

            call(mcp, "idea_debug_remove_breakpoint", breakpoint);
            assertEquals(0, call(mcp, "idea_debug_breakpoints", new JsonObject()).getAsJsonArray().size());
            args.addProperty("action", "resume"); call(mcp, "idea_debug_control", args); pump(() -> !live.isSuspended());
            args.addProperty("action", "pause"); call(mcp, "idea_debug_control", args); pump(live::isSuspended);
            assertTrue(call(mcp, "idea_debug_frames", frameArgs).getAsJsonObject().getAsJsonArray("frames").size() > 0);
        } finally {
            if (session != null) { session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor()); }
            call(mcp, "idea_debug_remove_breakpoint", breakpoint);
            mcp.close();
            target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS);
            com.intellij.testFramework.PsiTestUtil.removeSourceRoot(myFixture.getModule(), root);
            try (var files = Files.walk(directory)) { for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    static JsonElement call(CodexMcpServer server, String name, JsonObject args) throws Exception {
        CompletableFuture<JsonElement> response = CompletableFuture.supplyAsync(() -> {
            try {
                JsonObject request = new JsonObject(); request.addProperty("jsonrpc", "2.0"); request.addProperty("id", 1); request.addProperty("method", "tools/call");
                JsonObject params = new JsonObject(); params.addProperty("name", name); params.add("arguments", args); request.add("params", params);
                var http = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.url())).timeout(java.time.Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + server.token()).header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(request.toString())).build();
                var reply = java.net.http.HttpClient.newHttpClient().send(http, java.net.http.HttpResponse.BodyHandlers.ofString());
                assertEquals(200, reply.statusCode());
                JsonObject result = JsonParser.parseString(reply.body()).getAsJsonObject().getAsJsonObject("result");
                assertFalse(result.toString(), result.has("isError") && result.get("isError").getAsBoolean());
                return JsonParser.parseString(result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
            } catch (Exception failure) { throw new CompletionException(failure); }
        });
        pump(response::isDone); return response.get();
    }
    private static void pump(BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(20); }
        assertTrue("Timed out waiting for debugger", ready.getAsBoolean());
    }
}
