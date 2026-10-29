package com.github.redebug.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Real packaged agent in a child JVM; OSF contracts are fixtures, not bundled proprietary code. */
class OsfInstrumentationTest {
    @TempDir Path temporary;

    @Test void eagerCapturesOsfEntryAndPropagatesWithoutBusinessPackageIncludingOsf() throws Exception { probe("eager", true); }
    @Test void lazyRetransformsAlreadyLoadedOsfClasses() throws Exception { probe("lazy", true); }
    @Test void disabledPropagationStillCapturesOsfServletWithoutInjectingHeaders() throws Exception { probe("eager", false); }

    private void probe(String mode, boolean propagate) throws Exception {
        Path classes = Files.createDirectory(temporary.resolve("classes"));
        List<String> compile = new ArrayList<>(Arrays.asList("--release", "11", "-g", "-cp",
            System.getProperty("redebug.test.classpath"), "-d", classes.toString()));
        for (String name : Arrays.asList("HttpClient", "MicroServiceServlet", "Business", "OsfProbe")) {
            Path source = temporary.resolve(name + ".java");
            try (java.io.InputStream input = getClass().getResourceAsStream("/osf/" + name + ".java")) {
                assertNotNull(input); Files.copy(input, source);
            }
            compile.add(source.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, compile.toArray(new String[0])));
        Path output = temporary.resolve("recordings"), log = temporary.resolve("process.log");
        String options = "output64=" + encode(output.toString()) + ";include64=" + encode("fixture.osf")
            + ";port=0;token=osf-probe;startupMode=" + mode + ";propagateHttpTrace=" + propagate;
        String agent = System.getProperty("redebug.test.agentJar");
        Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin/java").toString(),
            "-Xverify:all", "-javaagent:" + agent + "=" + options, "-cp",
            classes + java.io.File.pathSeparator + agent + java.io.File.pathSeparator + System.getProperty("redebug.test.classpath"),
            "com.github.redebug.agent.OsfProbe", mode).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(40, TimeUnit.SECONDS), "OSF probe timed out: " + log);
            String logs = read(log);
            assertEquals(0, process.exitValue(), logs);
            assertTrue(logs.contains("OSF_PROBE_OK"), logs);
            assertFalse(logs.contains("Cannot instrument"), logs);
            assertFalse(logs.contains("instrumentation degraded"), logs);
            List<Path> recordings;
            try (java.util.stream.Stream<Path> stream = Files.list(output)) {
                recordings = stream.filter(path -> Files.isRegularFile(path.resolve("recording.json")))
                    .collect(Collectors.toList());
            }
            assertEquals(3, recordings.size(), "Nested servlet entry and idle calls must not add recordings");
            String trace = null;
            int businessRecordings = 0, failedCalls = 0;
            for (Path recording : recordings) {
                JsonObject manifest = JsonParser.parseString(read(recording.resolve("recording.json"))).getAsJsonObject();
                assertEquals(propagate, manifest.has("httpTrace"));
                if (propagate) {
                    String id = manifest.get("correlationId").getAsString();
                    if (trace == null) trace = id;
                    assertEquals(trace, id, "OSF child should continue the parent's trace");
                }
                String calls = read(recording.resolve("calls.jsonl"));
                if (calls.contains("\"methodName\":\"work\"")) {
                    businessRecordings++;
                    assertTrue(Files.size(recording.resolve("snapshots.jsonl")) > 0);
                }
                if (calls.contains("\"kind\":\"CALL_THROW\"")) failedCalls++;
            }
            assertEquals(2, businessRecordings);
            assertEquals(1, failedCalls);
        } finally { process.destroyForcibly(); }
    }

    private static String encode(String value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }
    private static String read(Path path) throws Exception { return new String(Files.readAllBytes(path), StandardCharsets.UTF_8); }
}
