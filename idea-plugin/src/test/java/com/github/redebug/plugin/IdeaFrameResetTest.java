package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.*;
import com.intellij.debugger.engine.*;
import com.intellij.execution.*;
import com.intellij.execution.configurations.RemoteConnection;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.*;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.xdebugger.*;
import java.nio.file.*;
import java.net.ServerSocket;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Reset and repeat an actual invocation, proving new inputs and retained heap effects. */
public final class IdeaFrameResetTest extends BasePlatformTestCase {
    public void testResetCurrentFrameThenChangeParameterAndRerun() throws Exception { resetAndRepeat(0); }
    public void testResetAncestorFrameRejectsStaleRequestsAndRerunsItsCallTree() throws Exception { resetAndRepeat(1); }
    private void resetAndRepeat(int selected) throws Exception {
        Files.createDirectories(Path.of(getProject().getBasePath()));
        Path directory = Files.createTempDirectory(Path.of(getProject().getBasePath()), "frame-reset-test");
        Path source = directory.resolve("ResetTarget.java");
        Files.writeString(source, """
            public class ResetTarget {
             public static void main(String[] args) throws Exception {
              State state = new State(); int input = 3;
              int result = calculate(state, input);
              System.out.println(result);
             }
             static int calculate(State state, int input) {
              state.executions++;
              return inner(state, input);
             }
             static int inner(State state, int input) {
              int result = input * 2;
              state.observed = input;
              return result;
             }
             static class State { int executions; int observed; }
            }
            """);
        Process compiler = new ProcessBuilder(System.getProperty("redebug.live.javac"), "-g", "-d", directory.toString(), source.toString()).inheritIO().start(); assertEquals(0, compiler.waitFor());
        var root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory);
        PsiTestUtil.addSourceRoot(myFixture.getModule(), root);
        com.intellij.openapi.project.DumbService.getInstance(getProject()).completeJustSubmittedTasks();
        IdeaDebugTools tools = new IdeaDebugTools(getProject());
        Process process = null; XDebugSession session = null;
        try (CodexMcpServer server = new CodexMcpServer(tools)) {
            JsonObject breakpoint = location(source, 13);
            call(server, "idea_debug_add_breakpoint", breakpoint);
            int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:" + port, "-cp", directory.toString(), "ResetTarget").redirectErrorStream(true).start();
            assertTrue(new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream())).readLine().contains("Listening"));
            var handler = new OSProcessHandler(process, "frame reset target");
            var javaSession = DebuggerManagerEx.getInstanceEx(getProject()).attachVirtualMachine(new DebugEnvironment() {
                public ExecutionResult createExecutionResult() { return new DefaultExecutionResult(handler); }
                public GlobalSearchScope getSearchScope() { return GlobalSearchScope.allScope(getProject()); }
                public boolean isRemote() { return true; }
                public RemoteConnection getRemoteConnection() { return new RemoteConnection(true, "127.0.0.1", Integer.toString(port), false); }
                public long getPollTimeout() { return 10000; }
                public String getSessionName() { return "frame reset target"; }
            });
            session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("frame reset target", null, new XDebugProcessStarter() {
                @Override public XDebugProcess start(XDebugSession session) { return JavaDebugProcess.create(session, javaSession); }
            });
            XDebugSession live = session; pump(live::isSuspended);
            String id = call(server, "idea_debug_sessions", new JsonObject()).getAsJsonArray().get(0).getAsJsonObject().get("session").getAsString();
            JsonObject read = object("session", id); read.addProperty("frame", 0);
            JsonObject before = call(server, "idea_debug_frames", read).getAsJsonObject();
            assertEquals("inner", before.getAsJsonArray("frames").get(0).getAsJsonObject().get("method").getAsString());
            assertEquals("6", before.getAsJsonObject("variables").get("result").getAsString());
            assertEquals("1", state(before).get("ResetTarget$State.executions").getAsString());
            assertTrue(before.getAsJsonArray("frames").get(selected).getAsJsonObject().get("canReset").getAsBoolean());
            int bottom = before.getAsJsonArray("frames").size() - 1;
            assertFalse(before.getAsJsonArray("frames").get(bottom).getAsJsonObject().get("canReset").getAsBoolean());
            JsonObject reset = object("session", id); reset.addProperty("frame", selected); reset.add("pause", before.get("pause")); reset.add("threadId", before.get("threadId"));
            JsonObject bad = reset.deepCopy(); bad.addProperty("pause", "stale"); assertError(server, bad, "Stale pause");
            bad = reset.deepCopy(); bad.addProperty("threadId", "wrong-thread"); assertError(server, bad, "thread changed");
            bad = reset.deepCopy(); bad.addProperty("frame", bottom); assertError(server, bad, "bottom frame");
            bad = reset.deepCopy(); bad.addProperty("frame", -1); assertError(server, bad, "frame must");
            JsonObject result = call(server, "idea_debug_reset_frame", reset).getAsJsonObject();
            assertEquals(selected + 1, result.get("droppedFrames").getAsInt());
            assertEquals(selected == 0 ? "calculate" : "main", result.getAsJsonObject("caller").get("method").getAsString());
            pump(() -> live.isSuspended() && live.getSuspendContext() != null);
            JsonObject after = call(server, "idea_debug_frames", read).getAsJsonObject();
            assertEquals(selected == 0 ? "calculate" : "main", after.getAsJsonArray("frames").get(0).getAsJsonObject().get("method").getAsString());
            assertFalse(before.get("pause").getAsString().equals(after.get("pause").getAsString()));
            assertEquals("1", state(after).get("ResetTarget$State.executions").getAsString()); // Heap did not rewind.
            assertError(server, reset, "Stale pause");
            JsonObject control = object("session", id); control.addProperty("action", "force_step_into"); call(server, "idea_debug_control", control);
            int entryLine = selected == 0 ? 12 : 8;
            pump(() -> live.isSuspended() && live.getCurrentPosition() != null && live.getCurrentPosition().getLine() + 1 == entryLine);
            JsonObject entry = call(server, "idea_debug_frames", read).getAsJsonObject();
            assertEquals("3", entry.getAsJsonObject("variables").get("input").getAsString());
            JsonObject assignment = object("session", id); assignment.addProperty("frame", 0); assignment.addProperty("target", "input"); assignment.addProperty("value", "7");
            call(server, "idea_debug_set_variable", assignment);
            assertEquals("7", call(server, "idea_debug_frames", read).getAsJsonObject().getAsJsonObject("variables").get("input").getAsString());
            control.addProperty("action", "resume"); call(server, "idea_debug_control", control);
            pump(() -> live.isSuspended() && live.getCurrentPosition() != null && live.getCurrentPosition().getLine() + 1 == 13);
            JsonObject repeated = call(server, "idea_debug_frames", read).getAsJsonObject();
            assertEquals("14", repeated.getAsJsonObject("variables").get("result").getAsString());
            assertEquals(selected == 0 ? "1" : "2", state(repeated).get("ResetTarget$State.executions").getAsString());
            call(server, "idea_debug_remove_breakpoint", breakpoint); call(server, "idea_debug_add_breakpoint", location(source, 5));
            call(server, "idea_debug_control", control);
            pump(() -> live.isSuspended() && live.getCurrentPosition() != null && live.getCurrentPosition().getLine() + 1 == 5);
            JsonObject completed = call(server, "idea_debug_frames", read).getAsJsonObject();
            assertEquals("14", completed.getAsJsonObject("variables").get("result").getAsString());
            assertEquals("7", state(completed).get("ResetTarget$State.observed").getAsString());
        } finally {
            if (session != null) { session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor()); }
            if (process != null) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
            com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(getProject(), () -> {
                var manager = XDebuggerManager.getInstance(getProject()).getBreakpointManager();
                for (var bp : manager.getAllBreakpoints()) if (bp.getSourcePosition() != null && bp.getSourcePosition().getFile().getPath().equals(source.toString())) manager.removeBreakpoint(bp);
            });
            PsiTestUtil.removeSourceRoot(myFixture.getModule(), root);
            try (var paths = Files.walk(directory)) { for (Path file : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    private static JsonObject state(JsonObject frame) { return frame.getAsJsonObject("variables").getAsJsonObject("state").getAsJsonObject("fields"); }
    private static JsonObject object(String key, String value) { JsonObject result = new JsonObject(); result.addProperty(key, value); return result; }
    private static JsonObject location(Path file, int line) { JsonObject result = object("file", file.toString()); result.addProperty("line", line); return result; }
    private static JsonElement call(CodexMcpServer server, String name, JsonObject args) throws Exception { try { return IdeaLiveDebugTest.call(server, name, args); } catch (Throwable failure) { throw new AssertionError(name + " " + args, failure); } }
    private static void assertError(CodexMcpServer server, JsonObject args, String message) throws Exception {
        var reading = CompletableFuture.supplyAsync(() -> {
            try {
                JsonObject request = object("jsonrpc", "2.0"); request.addProperty("id", 1); request.addProperty("method", "tools/call"); JsonObject params = object("name", "idea_debug_reset_frame"); params.add("arguments", args); request.add("params", params);
                var http = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.url())).header("Authorization", "Bearer " + server.token()).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(request.toString())).build();
                return JsonParser.parseString(java.net.http.HttpClient.newHttpClient().send(http, java.net.http.HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject().getAsJsonObject("result");
            } catch (Exception failure) { throw new CompletionException(failure); }
        }); pump(reading::isDone); JsonObject result = reading.get(); assertTrue(result.toString(), result.get("isError").getAsBoolean()); assertTrue(result.toString(), result.toString().contains(message));
    }
    private static void pump(BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(10); }
        assertTrue("Timed out waiting for frame reset", ready.getAsBoolean());
    }
}
