package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.*;
import com.intellij.debugger.engine.*;
import com.intellij.debugger.impl.DebuggerSession;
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
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** All mutations and rules go through HTTP MCP into actual child JVMs owned by IDEA. */
public final class IdeaDebugMutationTest extends BasePlatformTestCase {
    public void testConditionalBreakpointAndTypedAssignments() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.breakpoint("i == 2"); Target target = fixture.start("conditional"); pump(target.session::isSuspended);
            JsonObject variables = fixture.frame(target).getAsJsonObject("variables"); assertEquals("2", variables.get("i").getAsString());
            assertEquals("5", fixture.set(target, "amount", "42").get("before").getAsString());
            assertEquals("42", fixture.frame(target).getAsJsonObject("variables").get("amount").getAsString());
            assertEquals("0.8", fixture.set(target, "discount", "0.8").get("after").getAsString());
            assertEquals("77", fixture.set(target, "order.amount", "77").get("after").getAsString());
            assertEquals("9", fixture.set(target, "values[1]", "9").get("after").getAsString());
            assertEquals("new", fixture.set(target, "label", "\"new\"").get("after").getAsString());
            assertEquals("B", fixture.set(target, "grade", "'B'").get("after").getAsString());
            assertEquals("true", fixture.set(target, "flag", "true").get("after").getAsString());
            assertEquals("9223372036854775807", fixture.set(target, "counter", "9223372036854775807L").get("after").getAsString());
            assertTrue(fixture.set(target, "args", "null").get("after").isJsonNull());
            fixture.set(target, "order", "replacement");
            assertEquals("7", fixture.frame(target).getAsJsonObject("variables").getAsJsonObject("order").getAsJsonObject("fields").get("MutationTarget$Payload.amount").getAsString());
            fixture.set(target, "label", "null"); assertTrue(fixture.frame(target).getAsJsonObject("variables").get("label").isJsonNull());
            fixture.removeBreakpoint();
        }
    }
    public void testOnceRuleMutatesOnlyItsSessionAndPreservesUserBreakpoint() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.breakpoint("i == 2"); Target first = fixture.start("first"); pump(first.session::isSuspended);
            Target second = fixture.start("second"); pump(second.session::isSuspended);
            JsonObject rule = fixture.rule(first, "i == 4 && order.getAmount() == 7", "order.amount", "44");
            String id = fixture.call("idea_debug_add_rule", rule).getAsJsonObject().get("rule").getAsString();
            fixture.condition("i >= 6");
            fixture.resume(first); fixture.resume(second);
            pump(() -> first.session.isSuspended() && second.session.isSuspended());
            assertEquals("44", fixture.frame(first).getAsJsonObject("variables").getAsJsonObject("order").getAsJsonObject("fields").get("MutationTarget$Payload.amount").getAsString());
            assertEquals("7", fixture.frame(second).getAsJsonObject("variables").getAsJsonObject("order").getAsJsonObject("fields").get("MutationTarget$Payload.amount").getAsString());
            JsonObject status = fixture.status(id); assertEquals(status.toString(), "completed", status.get("phase").getAsString()); assertEquals(1, status.get("applications").getAsInt());
            assertEquals("7", status.getAsJsonObject("lastChange").get("before").getAsString());
            assertEquals("44", status.getAsJsonObject("lastChange").get("after").getAsString());
            assertEquals(1, fixture.call("idea_debug_breakpoints", new JsonObject()).getAsJsonArray().size());
            fixture.resume(first); pump(first.session::isSuspended); assertEquals(1, fixture.status(id).get("applications").getAsInt());
            fixture.call("idea_debug_remove_rule", object("rule", id));
        }
    }
    public void testAssignmentErrorsDoNotWriteAndFailedRuleKeepsPaused() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.breakpoint("i == 2"); Target target = fixture.start("errors"); pump(target.session::isSuspended);
            for (String[] invalid : new String[][]{{"tiny", "256"}, {"tiny", "1.5"}, {"order.fixed", "9"}, {"values[99]", "1"}, {"missing", "1"}, {"amount", "null"}, {"amount", "true"}, {"order", "42"}}) {
                JsonObject request = fixture.assignment(target, invalid[0], invalid[1]);
                JsonObject response = raw(fixture.server, "idea_debug_set_variable", request);
                assertTrue(response.toString(), response.get("isError").getAsBoolean());
            }
            assertEquals("1", fixture.frame(target).getAsJsonObject("variables").get("tiny").getAsString());
            String id = fixture.call("idea_debug_add_rule", fixture.rule(target, "i == 3", "missing", "1")).getAsJsonObject().get("rule").getAsString();
            fixture.removeBreakpoint(); fixture.resume(target);
            pump(() -> { try { return fixture.status(id).get("phase").getAsString().equals("failed"); } catch (Exception failure) { throw new RuntimeException(failure); } });
            pump(target.session::isSuspended);
            assertEquals(0, fixture.status(id).get("applications").getAsInt()); assertTrue(fixture.status(id).has("error"));
            assertEquals("3", fixture.frame(target).getAsJsonObject("variables").get("i").getAsString());
            String invalidCondition = fixture.call("idea_debug_add_rule", fixture.rule(target, "1", "amount", "1")).getAsJsonObject().get("rule").getAsString();
            fixture.resume(target);
            pump(() -> { try { return fixture.status(invalidCondition).get("phase").getAsString().equals("failed"); } catch (Exception failure) { throw new RuntimeException(failure); } });
            pump(target.session::isSuspended);
            assertTrue(fixture.status(invalidCondition).get("error").getAsString().contains("boolean"));
            assertEquals(0, fixture.status(invalidCondition).get("applications").getAsInt());
        }
    }
    public void testRepeatCancellationExpiryAndServerStopCleanup() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.breakpoint("i == 2"); Target target = fixture.start("cleanup"); pump(target.session::isSuspended);
            JsonObject repeated = fixture.rule(target, "i >= 3", "order.amount", "88"); repeated.addProperty("once", false);
            String id = fixture.call("idea_debug_add_rule", repeated).getAsJsonObject().get("rule").getAsString();
            fixture.condition("i >= 6"); fixture.resume(target); pump(target.session::isSuspended);
            assertTrue(fixture.status(id).toString(), fixture.status(id).get("applications").getAsInt() >= 3);
            fixture.call("idea_debug_remove_rule", object("rule", id));
            fixture.set(target, "order.amount", "9"); fixture.resume(target); pump(target.session::isSuspended);
            assertEquals("9", fixture.frame(target).getAsJsonObject("variables").getAsJsonObject("order").getAsJsonObject("fields").get("MutationTarget$Payload.amount").getAsString());
            JsonObject expiring = fixture.rule(target, "true", "order.amount", "66"); expiring.addProperty("seconds", 1);
            String expiringId = fixture.call("idea_debug_add_rule", expiring).getAsJsonObject().get("rule").getAsString();
            pump(() -> { try { return fixture.status(expiringId).get("phase").getAsString().equals("expired"); } catch (Exception failure) { throw new RuntimeException(failure); } });
            fixture.resume(target); pump(target.session::isSuspended);
            assertEquals(0, fixture.status(expiringId).get("applications").getAsInt());
            fixture.call("idea_debug_add_rule", fixture.rule(target, "true", "order.amount", "99"));
            fixture.server.close();
            target.session.resume(); pump(target.session::isSuspended);
            // Direct backend read is used only after the transport has intentionally been stopped.
            JsonObject args = object("session", fixture.id(target)); args.addProperty("frame", 0);
            var result = CompletableFuture.supplyAsync(() -> { try { return fixture.tools.call("idea_debug_frames", args); } catch (Exception failure) { throw new CompletionException(failure); } });
            pump(result::isDone);
            assertEquals("9", result.get().getAsJsonObject().getAsJsonObject("variables").getAsJsonObject("order").getAsJsonObject("fields").get("MutationTarget$Payload.amount").getAsString());
        }
    }
    public void testWaitingClassAndSessionStopCleanup() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.breakpoint("i == 2"); Target target = fixture.start("session-lifecycle"); pump(target.session::isSuspended);
            JsonObject waiting = fixture.rule(target, "true", "amount", "8"); waiting.addProperty("class", "never.loaded.Target");
            String pending = fixture.call("idea_debug_add_rule", waiting).getAsJsonObject().get("rule").getAsString();
            assertEquals("waiting_class", fixture.status(pending).get("phase").getAsString());
            assertEquals("cancelled", fixture.call("idea_debug_remove_rule", object("rule", pending)).getAsJsonObject().get("phase").getAsString());
            JsonObject late = fixture.rule(target, "value == 1", "value", "55"); late.addProperty("class", "MutationTarget$Late"); late.addProperty("method", "run"); late.addProperty("line", 14);
            String lateId = fixture.call("idea_debug_add_rule", late).getAsJsonObject().get("rule").getAsString();
            assertEquals("waiting_class", fixture.status(lateId).get("phase").getAsString());
            fixture.condition("i >= 6"); fixture.resume(target); pump(target.session::isSuspended);
            assertEquals(fixture.status(lateId).toString(), "completed", fixture.status(lateId).get("phase").getAsString());
            assertEquals("55", fixture.status(lateId).getAsJsonObject("lastChange").get("after").getAsString());
            String active = fixture.call("idea_debug_add_rule", fixture.rule(target, "false", "amount", "8")).getAsJsonObject().get("rule").getAsString();
            target.session.stop();
            pump(() -> { try { return fixture.status(active).get("phase").getAsString().equals("session_stopped"); } catch (Exception failure) { throw new RuntimeException(failure); } });
        }
    }
    private final class Fixture implements AutoCloseable {
        final Path directory, source;
        final com.intellij.openapi.vfs.VirtualFile root;
        final IdeaDebugTools tools = new IdeaDebugTools(getProject());
        final CodexMcpServer server;
        final List<Target> targets = new ArrayList<>();
        Fixture() throws Exception {
            Files.createDirectories(Path.of(getProject().getBasePath())); directory = Files.createTempDirectory(Path.of(getProject().getBasePath()), "mutation-test"); source = directory.resolve("MutationTarget.java");
            Files.writeString(source, "public class MutationTarget {\n public static void main(String[] args) throws Exception {\n  int amount = 5; double discount = 1.0; Payload order = new Payload(); Payload replacement = new Payload(); int[] values = {1,2}; String label = \"old\"; byte tiny = 1; char grade = 'A'; boolean flag = false; long counter = 0;\n  for (int i=0; i<1000; i++) {\n   amount = 5;\n   discount = discount + 0.0;\n   if (i == 4) new Late().run(); Thread.sleep(25);\n  }\n }\n static class Payload { int amount = 7; final int fixed = 1; int getAmount() { return amount; } }\n static class Late {\n  void run() {\n   int value = 1;\n   value = value + 1;\n   System.out.println(value);\n  }\n }\n}\n");
            Process compiler = new ProcessBuilder(System.getProperty("redebug.live.javac"), "-g", "-d", directory.toString(), source.toString()).inheritIO().start(); assertEquals(0, compiler.waitFor());
            root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory); PsiTestUtil.addSourceRoot(myFixture.getModule(), root);
            com.intellij.openapi.project.DumbService.getInstance(getProject()).completeJustSubmittedTasks(); server = new CodexMcpServer(tools);
        }
        JsonElement call(String name, JsonObject args) throws Exception { return IdeaLiveDebugTest.call(server, name, args); }
        void breakpoint(String condition) throws Exception { call("idea_debug_add_breakpoint", location()); condition(condition); }
        void condition(String condition) throws Exception { JsonObject args = location(); args.addProperty("condition", condition); call("idea_debug_set_condition", args); }
        JsonObject location() { JsonObject args = object("file", source.toString()); args.addProperty("line", 6); return args; }
        void removeBreakpoint() throws Exception { call("idea_debug_remove_breakpoint", location()); }
        Target start(String name) throws Exception {
            int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:" + port, "-cp", directory.toString(), "MutationTarget").redirectErrorStream(true).start();
            assertTrue(new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream())).readLine().contains("Listening"));
            var handler = new OSProcessHandler(process, name);
            DebuggerSession javaSession = DebuggerManagerEx.getInstanceEx(getProject()).attachVirtualMachine(new DebugEnvironment() {
                public ExecutionResult createExecutionResult() { return new DefaultExecutionResult(handler); }
                public GlobalSearchScope getSearchScope() { return GlobalSearchScope.allScope(getProject()); }
                public boolean isRemote() { return true; }
                public RemoteConnection getRemoteConnection() { return new RemoteConnection(true, "127.0.0.1", Integer.toString(port), false); }
                public long getPollTimeout() { return 10000; }
                public String getSessionName() { return name; }
            });
            XDebugSession session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab(name, null, new XDebugProcessStarter() {
                @Override public XDebugProcess start(XDebugSession session) { return JavaDebugProcess.create(session, javaSession); }
            });
            Target target = new Target(process, session); targets.add(target); return target;
        }
        String id(Target target) throws Exception {
            for (JsonElement item : tools.call("idea_debug_sessions", new JsonObject()).getAsJsonArray()) if (item.getAsJsonObject().get("name").getAsString().equals(target.session.getSessionName())) return item.getAsJsonObject().get("session").getAsString();
            throw new AssertionError("Missing session");
        }
        JsonObject frame(Target target) throws Exception { JsonObject args = object("session", id(target)); args.addProperty("frame", 0); return call("idea_debug_frames", args).getAsJsonObject(); }
        JsonObject assignment(Target target, String path, String value) throws Exception { JsonObject args = object("session", id(target)); args.addProperty("frame", 0); args.addProperty("target", path); args.addProperty("value", value); return args; }
        JsonObject set(Target target, String path, String value) throws Exception { return call("idea_debug_set_variable", assignment(target, path, value)).getAsJsonObject(); }
        void resume(Target target) throws Exception { JsonObject args = object("session", id(target)); args.addProperty("action", "resume"); call("idea_debug_control", args); }
        JsonObject rule(Target target, String condition, String path, String value) throws Exception { JsonObject args = object("session", id(target)); args.addProperty("class", "MutationTarget"); args.addProperty("method", "main"); args.addProperty("line", 6); args.addProperty("condition", condition); args.addProperty("target", path); args.addProperty("value", value); return args; }
        JsonObject status(String id) throws Exception { for (JsonElement item : call("idea_debug_rules", new JsonObject()).getAsJsonArray()) if (item.getAsJsonObject().get("rule").getAsString().equals(id)) return item.getAsJsonObject(); throw new AssertionError("Rule missing"); }
        @Override public void close() throws Exception {
            server.close();
            for (Target target : targets) { target.session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); com.intellij.openapi.util.Disposer.dispose(target.session.getRunContentDescriptor()); target.process.destroyForcibly(); target.process.waitFor(5, TimeUnit.SECONDS); }
            com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(getProject(), () -> {
                var manager = XDebuggerManager.getInstance(getProject()).getBreakpointManager();
                for (var breakpoint : manager.getAllBreakpoints()) if (breakpoint.getSourcePosition() != null && breakpoint.getSourcePosition().getFile().getPath().equals(source.toString())) manager.removeBreakpoint(breakpoint);
            });
            PsiTestUtil.removeSourceRoot(myFixture.getModule(), root);
            try (var paths = Files.walk(directory)) { for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    private record Target(Process process, XDebugSession session) { }
    private static JsonObject object(String key, String value) { JsonObject object = new JsonObject(); object.addProperty(key, value); return object; }
    private static JsonObject raw(CodexMcpServer server, String name, JsonObject args) throws Exception {
        var result = CompletableFuture.supplyAsync(() -> {
            try {
                JsonObject request = object("jsonrpc", "2.0"); request.addProperty("id", 1); request.addProperty("method", "tools/call"); JsonObject params = object("name", name); params.add("arguments", args); request.add("params", params);
                var http = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.url())).header("Authorization", "Bearer " + server.token()).header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(request.toString())).build();
                return JsonParser.parseString(java.net.http.HttpClient.newHttpClient().send(http, java.net.http.HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject().getAsJsonObject("result");
            } catch (Exception failure) { throw new CompletionException(failure); }
        }); pump(result::isDone); return result.get();
    }
    private static void pump(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!ready.getAsBoolean() && System.nanoTime() < end) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(10); }
        assertTrue("Timed out waiting for debugger", ready.getAsBoolean());
    }
}
