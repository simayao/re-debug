package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class InstrumentationTest {
    @TempDir Path temporary;

    @Test
    void realAgentPreservesApplicationBehaviorAndBalancesExceptionalCalls() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ");
        List<String> calls = Files.readAllLines(recording.resolve("calls.jsonl"));
        String thrown = calls.stream().filter(line -> line.contains("\"methodName\":\"divide\"")
            && line.contains("\"kind\":\"CALL_THROW\"")).findFirst().orElse("");
        assertTrue(thrown.contains("java.lang.ArithmeticException"), calls.toString());
        assertTrue(calls.stream().anyMatch(line -> line.contains("\"methodName\":\"after\"")
            && line.contains("\"parentCallId\":0,")), calls.toString());
        assertEquals(0, calls.stream().filter(line -> line.contains("\"methodName\":\"locallyCaught\"")
            && line.contains("\"kind\":\"CALL_THROW\"")).count(), calls.toString());
        long starts = calls.stream().filter(line -> line.contains("\"kind\":\"CALL_START\"")).count();
        long exits = calls.stream().filter(line -> !line.contains("\"kind\":\"CALL_START\"")).count();
        assertEquals(starts, exits, calls.toString());
        java.util.Map<String, Integer> exitCounts = new java.util.HashMap<>();
        java.util.Set<String> startIds = new java.util.HashSet<>();
        java.util.regex.Pattern ids = java.util.regex.Pattern.compile("\"callId\":(\\d+)");
        for (String call : calls) {
            java.util.regex.Matcher id = ids.matcher(call);
            assertTrue(id.find(), call);
            if (call.contains("\"kind\":\"CALL_START\"")) assertTrue(startIds.add(id.group(1)), call);
            else exitCounts.merge(id.group(1), 1, Integer::sum);
        }
        assertEquals(startIds, exitCounts.keySet());
        for (Integer count : exitCounts.values()) assertEquals(1, count.intValue());
        assertTrue(new String(Files.readAllBytes(recording.resolve("interactions.jsonl")), StandardCharsets.UTF_8)
            .contains("\"category\":\"TIME\""));
    }

    @Test
    void instrumentsClassCompiledBySelectedRuntimeJdk() throws Exception {
        Path source = temporary.resolve("RuntimeClassProbe.java"), classes = temporary.resolve("compiled");
        Files.createDirectories(classes);
        String code = "package fixture; public class RuntimeClassProbe {"
            + " public static int work(int value) { int result = value + 3; return result; }"
            + " public static void main(String[] args) {"
            + " com.github.redebug.agent.Recorder.RequestScope scope = com.github.redebug.agent.InstrumentationProbeSupport.begin();"
            + " if (work(4) != 7) throw new AssertionError();"
            + " com.github.redebug.agent.InstrumentationProbeSupport.finish(scope);"
            + " com.github.redebug.agent.InstrumentationProbeSupport.assertIdle();"
            + " System.out.println(\"PROBE_OK\"); System.exit(0); } }";
        Files.write(source, code.getBytes(StandardCharsets.UTF_8));
        Path runtimeJava = Paths.get(System.getProperty("redebug.test.javaExecutable", Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path javac = runtimeJava.resolveSibling(System.getProperty("os.name").toLowerCase().contains("win") ? "javac.exe" : "javac");
        Process compiler = new ProcessBuilder(javac.toString(), "-g", "-cp", System.getProperty("redebug.test.agentJar") + java.io.File.pathSeparator + System.getProperty("redebug.test.classpath"),
            "-d", classes.toString(), source.toString()).redirectErrorStream(true).start();
        assertTrue(compiler.waitFor(20, TimeUnit.SECONDS), "Compiler timed out");
        String errors = new String(readAll(compiler.getInputStream()), StandardCharsets.UTF_8);
        assertEquals(0, compiler.exitValue(), errors);
        Path recording = runProbe(";include64=Zml4dHVyZQ", "fixture.RuntimeClassProbe");
        assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0);
        assertTrue(new String(Files.readAllBytes(recording.resolve("calls.jsonl")), StandardCharsets.UTF_8).contains("\"methodName\":\"work\""));
    }

    @Test
    void defaultConfigurationCapturesHttpWithoutInstrumentingApplicationClasses() throws Exception {
        Path recording = runProbe("");
        assertEquals(0, Files.size(recording.resolve("calls.jsonl")));
        assertEquals(0, Files.size(recording.resolve("snapshots.jsonl")));
        assertTrue(new String(Files.readAllBytes(temporary.resolve("process.log")), StandardCharsets.UTF_8)
            .contains("Application tracing is disabled"));
    }

    @Test
    void recordBootstrapFieldHandlesPreserveTracingAndTimeCapture() throws Exception {
        Path source = temporary.resolve("RecordProbe.java");
        Path classes = temporary.resolve("compiled");
        Files.createDirectories(classes);
        String code = "package fixture; public record RecordProbe(String name, int value) {"
            + " public long time() { return System.currentTimeMillis(); }"
            + " public static void main(String[] args) {"
            + " com.github.redebug.agent.Recorder.RequestScope scope = com.github.redebug.agent.InstrumentationProbeSupport.begin();"
            + " RecordProbe a = new RecordProbe(\"sample\", 7);"
            + " if (!a.equals(new RecordProbe(\"sample\", 7)) || !a.toString().contains(\"sample\") || a.time() <= 0) throw new AssertionError();"
            + " a.hashCode(); com.github.redebug.agent.InstrumentationProbeSupport.finish(scope);"
            + " com.github.redebug.agent.InstrumentationProbeSupport.assertIdle();"
            + " System.out.println(\"PROBE_OK\"); System.exit(0); } }";
        Files.write(source, code.getBytes(StandardCharsets.UTF_8));
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "--release", "17", "-g", "-cp", System.getProperty("redebug.test.classpath"),
            "-d", classes.toString(), source.toString()));
        Path recording = runProbe(";include64=Zml4dHVyZQ", "fixture.RecordProbe");
        assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0);
        assertTrue(new String(Files.readAllBytes(recording.resolve("interactions.jsonl")), StandardCharsets.UTF_8)
            .contains("\"category\":\"TIME\""));
    }

    @Test
    void lazyModeRetransformsPreviouslyLoadedClassesAndSeparateLoadersExactlyOnce() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ;startupMode=lazy", "fixture.LazyPreparationProbe");
        String calls = new String(Files.readAllBytes(recording.resolve("calls.jsonl")), StandardCharsets.UTF_8);
        assertTrue(calls.contains("\"methodName\":\"work\""), calls);
        assertTrue(calls.contains("fixture.LazyPreparationProbe$Child"), calls);
        String interactions = new String(Files.readAllBytes(recording.resolve("interactions.jsonl")), StandardCharsets.UTF_8);
        assertEquals(2, interactions.split("\"category\":\"TIME\"", -1).length - 1, interactions);
        assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0);
    }

    @Test
    void lazyModePreservesSqlAndBoundParametersCreatedDuringStartup() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ;startupMode=lazy;redactJdbcParameters=false", "fixture.LazyJdbcProbe");
        String events = new String(Files.readAllBytes(recording.resolve("interactions.jsonl")), StandardCharsets.UTF_8);
        assertTrue(events.contains("select ? as item"), events);
        assertTrue(events.contains("startup-value"), events);
        assertTrue(events.contains("JDBC_RESULT"), events + new String(Files.readAllBytes(temporary.resolve("process.log")), StandardCharsets.UTF_8));
        assertFalse(events.contains("discarded"), events);
    }

    private Path runProbe(String includeOption) throws Exception {
        return runProbe(includeOption, "fixture.InstrumentationProbe");
    }

    @Test
    void realAgentSettlesExecutorAndSpringAdviceSubmissionsWithoutDuplicateLeases() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ", "fixture.AsyncInstrumentationProbe");
        String manifest = new String(Files.readAllBytes(recording.resolve("recording.json")), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("\"rejected\":3"), manifest);
        assertTrue(manifest.contains("\"cancelled\":4"), manifest);
        assertTrue(manifest.contains("\"timedOut\":0"), manifest);
    }

    private Path runProbe(String includeOption, String mainClass) throws Exception {
        return runProbe(includeOption, mainClass, false);
    }

    @Test
    void lazyModeCapturesPreviouslyLoadedSpringExecutorsWithoutDuplicateLeases() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ;startupMode=lazy", "fixture.AsyncInstrumentationProbe");
        String manifest = new String(Files.readAllBytes(recording.resolve("recording.json")), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("\"rejected\":3"), manifest);
        assertTrue(manifest.contains("\"cancelled\":4"), manifest);
        assertTrue(manifest.contains("\"timedOut\":0"), manifest);
    }

    @Test
    void unresolvedUnrelatedCallsDoNotPreventTimeCaptureOrLineTracing() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ", "fixture.MethodResolutionProbe");
        assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0);
        assertTrue(new String(Files.readAllBytes(recording.resolve("interactions.jsonl")), StandardCharsets.UTF_8)
            .contains("\"category\":\"TIME\""));
    }

    @Test
    void realAgentCapturesLinesWhenHostProvidesOldAsm() throws Exception {
        Path recording = runProbe(";include64=Zml4dHVyZQ", "fixture.OldAsmCompatibilityProbe", true);
        assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0,
            "Line snapshots must remain available with ASM 7 on the host classpath");
    }

    private static byte[] readAll(java.io.InputStream input) throws java.io.IOException {
        try (java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private Path runProbe(String includeOption, String mainClass, boolean oldHostAsm) throws Exception {
        Path output = temporary.resolve("recordings");
        Path log = temporary.resolve("process.log");
        String encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8));
        String options = "output64=" + encoded + includeOption + ";port=0;token=probe";
        Process process = new ProcessBuilder(System.getProperty("redebug.test.javaExecutable", Paths.get(System.getProperty("java.home"), "bin", "java").toString()),
            "-Xverify:all", "-javaagent:" + System.getProperty("redebug.test.agentJar") + "=" + options,
            "-cp", (oldHostAsm ? System.getProperty("redebug.test.hostAsm") + java.io.File.pathSeparator : "")
                + System.getProperty("redebug.test.agentJar") + java.io.File.pathSeparator
                + temporary.resolve("compiled") + java.io.File.pathSeparator
                + System.getProperty("redebug.test.classpath"), mainClass, includeOption.contains("startupMode=lazy") ? "prepare" : "eager")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), () -> {
                try { return "probe timed out: " + new String(Files.readAllBytes(log), StandardCharsets.UTF_8); }
                catch (java.io.IOException unavailable) { return "probe timed out"; }
            });
            String logs = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), logs);
            assertTrue(logs.contains("PROBE_OK"), logs);
            assertFalse(logs.contains("Cannot instrument"), logs);
            assertFalse(logs.contains("instrumentation degraded"), logs);
            try (java.util.stream.Stream<Path> paths = Files.list(output)) {
                return paths.filter(path -> !path.getFileName().toString().startsWith(".")).findFirst().get();
            }
        } finally { process.destroyForcibly(); }
    }
}
