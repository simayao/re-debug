package com.github.redebug.standalone;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class LiveDebuggerTest {
    @TempDir Path root;
    @Test void breakpointStepAndDisconnectReleaseRealTarget() throws Exception {
        Path source = root.resolve("DebugTarget.java");
        Files.writeString(source, String.join("\n",
            "public class DebugTarget {",
            "  public static void main(String[] args) throws Exception {",
            "    Thread.sleep(3000);",
            "    compute();",
            "  }",
            "  static void compute() throws Exception {",
            "    int value = 42; int[] values = {3, 7}; Data data = new Data();",
            "    value += 1;",
            "    System.out.println(value);",
            "    Thread.sleep(300);",
            "  }",
            "  static class Data { int count = 9; }",
            "}"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Process javac = new ProcessBuilder(bin.resolve("javac").toString(), "-g", source.toString()).redirectErrorStream(true).start();
        assertTrue(javac.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, javac.exitValue());
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Path log = root.resolve("target.log");
        Process target = new ProcessBuilder(bin.resolve("java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port,
            "-cp", root.toString(), "DebugTarget").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        LiveDebugger debugger = null;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (debugger == null && System.nanoTime() < deadline && target.isAlive()) {
                try { debugger = LiveDebugger.connect(port); } catch (java.io.IOException notReady) { Thread.sleep(100); }
            }
            assertNotNull(debugger, () -> "JDWP unavailable: " + read(log));
            debugger.setBreakpoint("DebugTarget", 8);
            LiveDebugger.Status hit = awaitSuspended(debugger);
            assertEquals(8, hit.frames().get(0).line());
            assertTrue(hit.variables().stream().anyMatch(v -> v.name().equals("value") && v.value().equals("42")));
            assertEquals(new java.math.BigDecimal("86"), debugger.evaluate("(value + 1) * 2"));
            assertEquals(true, debugger.evaluate("value >= 42 && value != 43"));
            assertEquals(new java.math.BigDecimal("16"), debugger.evaluate("data.count + values[1]"));
            assertEquals(new java.math.BigDecimal("2"), debugger.evaluate("values.length"));
            assertEquals(true, debugger.evaluate("data != null"));
            assertEquals(false, debugger.evaluate("data == null && data.unknown > 0"));
            assertEquals(true, debugger.evaluate("data != null || data.unknown > 0"));
            assertEquals(true, debugger.evaluate("true || 1 / 0 > 0"));
            assertEquals("DebugTarget$Data", ((java.util.Map<?, ?>) debugger.evaluate("data")).get("type"));
            LiveDebugger attached = debugger;
            assertThrows(java.io.IOException.class, () -> attached.evaluate("System.exit(0)"));
            assertThrows(java.io.IOException.class, () -> attached.evaluate("values[100]"));
            assertThrows(java.io.IOException.class, () -> attached.evaluate("data.unknown"));
            assertThrows(java.io.IOException.class, () -> attached.evaluate("true || data.unknown("));
            debugger.selectFrame(1);
            assertEquals(1, debugger.status().selectedFrame());
            assertEquals("main", debugger.status().frames().get(1).method());
            assertTrue(debugger.status().variables().stream().anyMatch(v -> v.name().equals("args")));
            debugger.selectFrame(0);
            debugger.setVariable("value", new com.google.gson.JsonPrimitive(100));
            assertTrue(debugger.status().variables().stream().anyMatch(v -> v.name().equals("value") && v.value().equals("100")));
            debugger.resume("over");
            LiveDebugger.Status step = awaitSuspended(debugger);
            assertEquals(9, step.frames().get(0).line());
            assertTrue(step.variables().stream().anyMatch(v -> v.name().equals("value") && v.value().equals("101")));
            debugger.close(); debugger = null;
            assertTrue(target.waitFor(10, TimeUnit.SECONDS), "Detached target must resume and finish");
            assertEquals(0, target.exitValue()); assertTrue(read(log).contains("101"));
        } finally {
            if (debugger != null) debugger.close();
            if (target.isAlive()) { target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS); }
        }
    }
    @Test void managesMultipleBreakpointsIncludingClassLoadedLater() throws Exception {
        Path first = root.resolve("FirstTarget.java"), later = root.resolve("LaterTarget.java");
        Files.writeString(first, String.join("\n",
            "public class FirstTarget {",
            "  public static void main(String[] args) throws Exception {",
            "    Thread.sleep(3000);",
            "    int first = 1;",
            "    first++;",
            "    LaterTarget.run();",
            "    System.out.println(first);",
            "  }",
            "}"));
        Files.writeString(later, String.join("\n", "public class LaterTarget {", "  static void run() {", "    int other = 2;", "    System.out.println(other);", "  }", "}"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Process compiler = new ProcessBuilder(bin.resolve("javac").toString(), "-g", first.toString(), later.toString()).redirectErrorStream(true).start();
        assertTrue(compiler.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, compiler.exitValue());
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Path log = root.resolve("multiple.log");
        Process target = new ProcessBuilder(bin.resolve("java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port,
            "-cp", root.toString(), "FirstTarget").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        LiveDebugger debugger = null;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (debugger == null && System.nanoTime() < deadline && target.isAlive()) {
                try { debugger = LiveDebugger.connect(port); } catch (java.io.IOException notReady) { Thread.sleep(100); }
            }
            assertNotNull(debugger, () -> "JDWP unavailable: " + read(log));
            debugger.setBreakpoint("FirstTarget", 5, "first == 2 && missing.value == 1"); debugger.setBreakpoint("FirstTarget", 6, "first == 2 || missing.value == 1"); debugger.setBreakpoint("LaterTarget", 4);
            debugger.setBreakpoint("FirstTarget", 5);
            assertEquals(3, debugger.status().breakpointList().size());
            assertTrue(debugger.status().breakpointList().stream().anyMatch(bp -> bp.className().equals("LaterTarget") && bp.locations() == 0));
            LiveDebugger.Status secondHit = awaitSuspended(debugger); assertEquals(6, secondHit.frames().get(0).line());
            debugger.removeBreakpoint("FirstTarget", 5); debugger.removeBreakpoint("FirstTarget", 6); debugger.resume("continue");
            LiveDebugger.Status laterHit = awaitSuspended(debugger);
            assertEquals("LaterTarget", laterHit.frames().get(0).className()); assertEquals(4, laterHit.frames().get(0).line());
            assertTrue(laterHit.breakpointList().stream().anyMatch(bp -> bp.className().equals("LaterTarget") && bp.locations() > 0));
            debugger.removeBreakpoint("LaterTarget", 4); assertTrue(debugger.status().breakpointList().isEmpty());
            debugger.resume("continue"); assertTrue(target.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, target.exitValue());
        } finally {
            if (debugger != null) debugger.close();
            if (target.isAlive()) { target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS); }
        }
    }
    @Test void concurrentBreakpointsQueueAndDisconnectReleasesThreads() throws Exception {
        Path source = root.resolve("ConcurrentTarget.java");
        Files.writeString(source, String.join("\n",
            "public class ConcurrentTarget {",
            "  public static void main(String[] args) throws Exception {",
            "    Thread.sleep(2500);",
            "    Thread a = new Thread(() -> hit(), \"worker-a\");",
            "    Thread b = new Thread(() -> hit(), \"worker-b\");",
            "    a.start(); b.start(); a.join(); b.join();",
            "    System.out.println(\"DONE\");",
            "  }",
            "  static void hit() {",
            "    int value = 1;",
            "    value++;",
            "    System.out.println(value);",
            "  }",
            "}"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Process compiler = new ProcessBuilder(bin.resolve("javac").toString(), "-g", source.toString()).redirectErrorStream(true).start();
        assertTrue(compiler.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, compiler.exitValue());
        for (boolean disconnect : new boolean[] { false, true }) {
            int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            Path log = root.resolve("concurrent-" + disconnect + ".log");
            Process target = new ProcessBuilder(bin.resolve("java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port,
                "-cp", root.toString(), "ConcurrentTarget").redirectErrorStream(true).redirectOutput(log.toFile()).start();
            LiveDebugger debugger = null;
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (debugger == null && System.nanoTime() < deadline && target.isAlive()) {
                    try { debugger = LiveDebugger.connect(port); } catch (java.io.IOException notReady) { Thread.sleep(100); }
                }
                assertNotNull(debugger, () -> "JDWP unavailable: " + read(log));
                debugger.setBreakpoint("ConcurrentTarget", 11);
                LiveDebugger.Status status; deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                do { status = debugger.status(); if (status.state().equals("suspended") && status.pendingStops() == 1) break; Thread.sleep(25); } while (System.nanoTime() < deadline);
                assertEquals("suspended", status.state()); assertEquals(1, status.pendingStops()); assertEquals(0, status.skippedStops());
                assertEquals(2, status.stoppedThreads().size());
                LiveDebugger.StoppedThread first = status.stoppedThreads().stream().filter(LiveDebugger.StoppedThread::selected).findFirst().orElseThrow();
                LiveDebugger.StoppedThread other = status.stoppedThreads().stream().filter(stop -> !stop.selected()).findFirst().orElseThrow();
                McpServer mcp = new McpServer(root, "secret", true, false);
                mcp.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
                var debuggerField = McpServer.class.getDeclaredField("debugger"); debuggerField.setAccessible(true); debuggerField.set(mcp, debugger);
                var mcpStatus = com.google.gson.JsonParser.parseString(mcpText(mcp(mcp, "debug_status", new com.google.gson.JsonObject()))).getAsJsonObject();
                assertEquals(2, mcpStatus.getAsJsonArray("stoppedThreads").size());
                var threadArgs = new com.google.gson.JsonObject(); threadArgs.addProperty("threadId", other.id());
                assertFalse(mcp(mcp, "debug_select_thread", threadArgs).get("isError").getAsBoolean());
                status = debugger.status();
                assertEquals(other.name(), status.thread()); assertEquals(1, status.pendingStops());
                assertTrue(status.variables().stream().anyMatch(v -> v.name().equals("value") && v.value().equals("1")));
                if (!disconnect) debugger.setVariable("value", new com.google.gson.JsonPrimitive(10));
                debugger.selectThread(first.id()); status = debugger.status(); assertEquals(first.name(), status.thread());
                assertTrue(status.variables().stream().anyMatch(v -> v.name().equals("value") && v.value().equals("1")));
                LiveDebugger attached = debugger;
                assertThrows(java.io.IOException.class, () -> attached.selectThread("0"));
                assertFalse(target.waitFor(200, TimeUnit.MILLISECONDS));
                if (!disconnect) {
                    String firstThread = status.thread(); debugger.resume("over"); status = debugger.status();
                    assertEquals("suspended", status.state()); assertNotEquals(firstThread, status.thread());
                    deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    do { status = debugger.status(); if (status.pendingStops() == 1) break; Thread.sleep(25); } while (System.nanoTime() < deadline);
                    assertEquals(1, status.pendingStops(), "The first thread's step should remain active while another stop is selected");
                    debugger.resume("continue"); status = debugger.status();
                    assertEquals("suspended", status.state()); assertEquals(firstThread, status.thread()); assertEquals(12, status.frames().get(0).line());
                    debugger.resume("continue");
                }
                debugger.close(); debugger = null;
                assertTrue(target.waitFor(10, TimeUnit.SECONDS), "Detached target must resume all threads");
                assertEquals(0, target.exitValue()); assertTrue(read(log).contains("DONE"));
                if (!disconnect) assertTrue(read(log).lines().anyMatch(line -> line.equals("11")));
            } finally { if (debugger != null) debugger.close(); if (target.isAlive()) { target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS); } }
        }
    }
    @Test void concurrentStopQueueIsBoundedAndReportsOverflow() throws Exception {
        Path source = root.resolve("OverflowTarget.java");
        Files.writeString(source, String.join("\n", "public class OverflowTarget {", "  public static void main(String[] args) throws Exception {",
            "    Thread.sleep(2500);", "    Thread[] workers = new Thread[18];", "    for (int i = 0; i < workers.length; i++) workers[i] = new Thread(() -> hit());",
            "    for (Thread worker : workers) worker.start();", "    for (Thread worker : workers) worker.join();", "    System.out.println(\"DONE\");", "  }",
            "  static void hit() {", "    int value = 1;", "    value++;", "    System.out.println(value);", "  }", "}"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Process compiler = new ProcessBuilder(bin.resolve("javac").toString(), "-g", source.toString()).redirectErrorStream(true).start();
        assertTrue(compiler.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, compiler.exitValue());
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Path log = root.resolve("overflow.log");
        Process target = new ProcessBuilder(bin.resolve("java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port,
            "-cp", root.toString(), "OverflowTarget").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        LiveDebugger debugger = null;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (debugger == null && System.nanoTime() < deadline && target.isAlive()) {
                try { debugger = LiveDebugger.connect(port); } catch (java.io.IOException notReady) { Thread.sleep(100); }
            }
            assertNotNull(debugger, () -> "JDWP unavailable: " + read(log));
            debugger.setBreakpoint("OverflowTarget", 12);
            LiveDebugger.Status status; deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            do { status = debugger.status(); if (status.pendingStops() == 15 && status.skippedStops() >= 2) break; Thread.sleep(25); } while (System.nanoTime() < deadline);
            assertEquals(15, status.pendingStops()); assertEquals(2, status.skippedStops());
            debugger.close(); debugger = null;
            assertTrue(target.waitFor(10, TimeUnit.SECONDS), "Disconnect must release all retained stops");
            assertEquals(0, target.exitValue()); assertTrue(read(log).contains("DONE"));
        } finally { if (debugger != null) debugger.close(); if (target.isAlive()) { target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS); } }
    }
    @Test void codingAgentCanDebugRealTarget() throws Exception {
        Path source = root.resolve("McpTarget.java");
        Files.writeString(source, String.join("\n", "public class McpTarget {", "  public static void main(String[] args) throws Exception {", "    Thread.sleep(3000);", "    int number = 7;", "    number++;", "    System.out.println(number);", "  }", "}"));
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Process compiler = new ProcessBuilder(bin.resolve("javac").toString(), "-g", source.toString()).start();
        assertTrue(compiler.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, compiler.exitValue());
        int port; try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        Path log = root.resolve("mcp.log");
        Process target = new ProcessBuilder(bin.resolve("java").toString(), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:" + port, "-cp", root.toString(), "McpTarget").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            McpServer server = new McpServer(root, "secret", true, false);
            server.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            com.google.gson.JsonObject portArg = new com.google.gson.JsonObject(); portArg.addProperty("port", port);
            com.google.gson.JsonObject result = null; long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            do { result = mcp(server, "debug_connect", portArg); if (!result.get("isError").getAsBoolean()) break; Thread.sleep(100); } while (System.nanoTime() < deadline);
            assertFalse(result.get("isError").getAsBoolean());
            com.google.gson.JsonObject bp = new com.google.gson.JsonObject(); bp.addProperty("className", "McpTarget"); bp.addProperty("line", 5); bp.addProperty("condition", "number == 7");
            assertFalse(mcp(server, "debug_set_breakpoint", bp).get("isError").getAsBoolean());
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8); String status = "";
            do { status = mcpText(mcp(server, "debug_status", new com.google.gson.JsonObject())); if (status.contains("suspended")) break; Thread.sleep(50); } while (System.nanoTime() < deadline);
            assertTrue(status.contains("suspended"), status);
            var debugStatus = com.google.gson.JsonParser.parseString(status).getAsJsonObject();
            var threadArgs = new com.google.gson.JsonObject(); threadArgs.addProperty("threadId", debugStatus.getAsJsonArray("stoppedThreads").get(0).getAsJsonObject().get("id").getAsString());
            assertFalse(mcp(server, "debug_select_thread", threadArgs).get("isError").getAsBoolean());
            threadArgs.addProperty("threadId", "0"); assertTrue(mcp(server, "debug_select_thread", threadArgs).get("isError").getAsBoolean());
            com.google.gson.JsonObject expression = new com.google.gson.JsonObject(); expression.addProperty("expression", "number * 3");
            assertEquals(21, com.google.gson.JsonParser.parseString(mcpText(mcp(server, "debug_evaluate", expression))).getAsJsonObject().get("value").getAsInt());
            expression.addProperty("expression", "null");
            assertTrue(com.google.gson.JsonParser.parseString(mcpText(mcp(server, "debug_evaluate", expression))).getAsJsonObject().get("value").isJsonNull());
            com.google.gson.JsonObject variable = new com.google.gson.JsonObject(); variable.addProperty("name", "number"); variable.addProperty("value", 40);
            assertFalse(mcp(server, "debug_set_variable", variable).get("isError").getAsBoolean());
            com.google.gson.JsonObject resume = new com.google.gson.JsonObject(); resume.addProperty("mode", "continue");
            assertFalse(mcp(server, "debug_resume", resume).get("isError").getAsBoolean());
            assertFalse(mcp(server, "debug_disconnect", new com.google.gson.JsonObject()).get("isError").getAsBoolean());
            assertTrue(target.waitFor(10, TimeUnit.SECONDS)); assertTrue(read(log).contains("41"));
        } finally { if (target.isAlive()) { target.destroyForcibly(); target.waitFor(5, TimeUnit.SECONDS); } }
    }
    private static com.google.gson.JsonObject mcp(McpServer server, String name, com.google.gson.JsonObject arguments) {
        var request = new com.google.gson.JsonObject(); request.addProperty("jsonrpc", "2.0"); request.addProperty("id", 1); request.addProperty("method", "tools/call");
        var params = new com.google.gson.JsonObject(); params.addProperty("name", name); params.add("arguments", arguments); request.add("params", params);
        return server.handle(request.toString()).getAsJsonObject("result");
    }
    private static String mcpText(com.google.gson.JsonObject result) { return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString(); }
    private static LiveDebugger.Status awaitSuspended(LiveDebugger debugger) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10); LiveDebugger.Status result;
        do { result = debugger.status(); if (result.state().equals("suspended")) return result; Thread.sleep(50); } while (System.nanoTime() < deadline && !result.state().equals("disconnected"));
        fail("Target did not suspend: " + result); return null;
    }
    private static String read(Path file) { try { return Files.readString(file); } catch (Exception e) { return e.toString(); } }
}
