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
    void defaultConfigurationCapturesHttpWithoutInstrumentingApplicationClasses() throws Exception {
        Path recording = runProbe("");
        assertEquals(0, Files.size(recording.resolve("calls.jsonl")));
        assertEquals(0, Files.size(recording.resolve("snapshots.jsonl")));
        assertTrue(new String(Files.readAllBytes(temporary.resolve("process.log")), StandardCharsets.UTF_8)
            .contains("Application tracing is disabled"));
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

    private Path runProbe(String includeOption, String mainClass, boolean oldHostAsm) throws Exception {
        Path output = temporary.resolve("recordings");
        Path log = temporary.resolve("process.log");
        String encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8));
        String options = "output64=" + encoded + includeOption + ";port=0;token=probe";
        Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xverify:all", "-javaagent:" + System.getProperty("redebug.test.agentJar") + "=" + options,
            "-cp", (oldHostAsm ? System.getProperty("redebug.test.hostAsm") + java.io.File.pathSeparator : "")
                + System.getProperty("redebug.test.agentJar") + java.io.File.pathSeparator
                + System.getProperty("redebug.test.classpath"), mainClass)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "probe timed out");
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
