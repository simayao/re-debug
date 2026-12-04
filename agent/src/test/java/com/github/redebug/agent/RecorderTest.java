package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RecorderTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void recordsExactlyOneArmedRequestAndWritesReplayFiles() throws Exception {
        AgentConfig config = AgentConfig.parse("output64=" + encode(temporaryDirectory.toString())
            + ";include64=" + encode("com.acme") + ";maxEvents=1000");
        Recorder.initialize(config);

        assertTrue(Recorder.armNext());
        RequestCapture request = RequestCapture.wrap(new FakeRequest(), 1024);
        Recorder.RequestScope requestScope = Recorder.begin(request);
        Recorder.MethodScope methodScope = Recorder.methodEnter("com.acme.OrderService", "place", "(I)V",
            null, new Object[] { 7 });
        Recorder.line(methodScope, 42, new String[] { "orderId" }, new Object[] { 7 });
        Recorder.methodExit(methodScope, "created", null);
        Recorder.finish(requestScope, new FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();

        Path recording;
        try (java.util.stream.Stream<Path> paths = Files.list(temporaryDirectory)) {
            recording = paths.filter(Files::isDirectory).findFirst().orElseThrow(AssertionError::new);
        }
        String manifest = readText(recording.resolve("recording.json"));
        assertTrue(manifest.contains("\"schemaVersion\":2"));
        assertTrue(manifest.contains("\"method\":\"POST\""));
        assertTrue(manifest.contains("\"status\":201"));
        String calls = readText(recording.resolve("calls.jsonl"));
        assertTrue(calls.contains("\"kind\":\"CALL_START\""));
        assertTrue(calls.contains("\"kind\":\"CALL_END\""));
        assertTrue(calls.contains("\"callId\":"));
        String snapshots = readText(recording.resolve("snapshots.jsonl"));
        assertTrue(snapshots.contains("\"line\":42"));
        assertTrue(snapshots.contains("\"name\":\"orderId\""));
        assertTrue(snapshots.contains("\"value\":7"));
        assertTrue(Files.isRegularFile(recording.resolve("request-body.bin")));
        assertTrue(Recorder.armNext());
        assertEquals("armed", Recorder.status());
        Recorder.disarm();
    }

    @Test
    void replaysRecordedWallClockValuesInCallOrder() throws Exception {
        AgentConfig config = AgentConfig.parse("output64=" + encode(temporaryDirectory.toString()));
        Recorder.initialize(config);
        assertTrue(Recorder.armNext());
        Recorder.RequestScope scope = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));

        long first = DeterministicTime.currentTimeMillis();
        long second = DeterministicTime.currentTimeMillis();
        Recorder.finish(scope, new FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();

        Path source = onlyRecording();
        assertTrue(readText(source.resolve("interactions.jsonl")).contains("\"category\":\"TIME\""));
        assertTrue(Recorder.armReplay(source));
        Recorder.RequestScope replayScope = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));
        assertEquals(first, DeterministicTime.currentTimeMillis());
        assertEquals(second, DeterministicTime.currentTimeMillis());
        Recorder.finish(replayScope, new FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();
    }

    @Test
    void recordsJdbcSqlParametersAndResultValues() throws Exception {
        AgentConfig config = AgentConfig.parse("output64=" + encode(temporaryDirectory.toString()) + ";redactJdbcParameters=false");
        Recorder.initialize(config);
        assertTrue(Recorder.armNext());
        Recorder.RequestScope scope = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));

        Object statement = new Object();
        JdbcCapture.prepared(statement, "select name from customer where id = ?");
        JdbcCapture.parameter(statement, 1, 42);
        JdbcCapture.executed(statement, "executeQuery", null, true, null);
        JdbcCapture.resultValue(statement, "name", "Ada");
        Recorder.finish(scope, new FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();

        String interactions = readText(onlyRecording().resolve("interactions.jsonl"));
        assertTrue(interactions.contains("select name from customer where id = ?"));
        assertTrue(interactions.contains("\"1\":\"42\""));
        assertTrue(interactions.contains("\"value\":\"Ada\""));
        assertFalse(interactions.contains(statement.getClass().getName() + "@"));
    }

    @Test
    void idleJdbcSkipsValuesButRetainsPreexistingSqlParametersAndClear() throws Exception {
        Recorder.initialize(AgentConfig.parse("output64=" + encode(temporaryDirectory.toString()) + ";redactJdbcParameters=false"));
        CharSequence poison = new CharSequence() {
            public int length() { throw new AssertionError("idle value inspected"); }
            public char charAt(int index) { throw new AssertionError(); }
            public CharSequence subSequence(int start, int end) { throw new AssertionError(); }
            public String toString() { throw new AssertionError("idle value serialized"); }
        };
        Object statement = new Object();
        JdbcCapture.prepared(statement, "select ?"); JdbcCapture.parameter(statement, 1, "old");
        JdbcCapture.executed(statement, "executeQuery", null, poison, null);
        JdbcCapture.resultValue(statement, "column", poison);
        JdbcCapture.clearParameters(statement); JdbcCapture.parameter(statement, 1, "current");
        assertTrue(Recorder.armNext());
        Recorder.RequestScope scope = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));
        JdbcCapture.executed(statement, "executeQuery", null, true, null);
        Recorder.finish(scope, new FakeResponse(), null); InstrumentationProbeSupport.awaitPublication();
        String interactions = readText(onlyRecording().resolve("interactions.jsonl"));
        assertTrue(interactions.contains("select ?")); assertTrue(interactions.contains("current")); assertFalse(interactions.contains("old"));
    }

    @Test
    void keepsAsyncChildLinkedAndPersistsAfterItCompletes() throws Exception {
        Recorder.initialize(AgentConfig.parse("output64=" + encode(temporaryDirectory.toString())));
        assertTrue(Recorder.armNext());
        Recorder.RequestScope request = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));
        Recorder.MethodScope parent = Recorder.methodEnter("com.acme.Controller", "handle", "()V");
        Runnable deferred = AsyncContext.wrap(new Runnable() {
            @Override public void run() {
                Recorder.MethodScope child = Recorder.methodEnter("com.acme.Worker", "run", "()V");
                Recorder.methodExit(child, null);
            }
        });
        Recorder.methodExit(parent, null);
        Recorder.finish(request, new FakeResponse(), null);
        try (java.util.stream.Stream<Path> paths = Files.list(temporaryDirectory)) {
            assertFalse(paths.anyMatch(Files::isDirectory));
        }

        deferred.run();

        String calls = readText(onlyRecording().resolve("calls.jsonl"));
        assertTrue(calls.contains("\"className\":\"com.acme.Worker\""));
        assertTrue(calls.contains("\"parentCallId\":1"));
    }

    private Path onlyRecording() throws IOException {
        InstrumentationProbeSupport.awaitPublication();
        try (java.util.stream.Stream<Path> paths = Files.list(temporaryDirectory)) {
            return paths.filter(Files::isDirectory)
                .filter(path -> !path.getFileName().toString().startsWith("."))
                .findFirst().orElseThrow(AssertionError::new);
        }
    }

    @Test
    void freezesMutableObjectsAndReturnValuesBeforeTheyChange() throws Exception {
        Recorder.initialize(AgentConfig.parse("output64=" + encode(temporaryDirectory.toString())));
        assertTrue(Recorder.armNext());
        Recorder.RequestScope request = Recorder.begin(RequestCapture.wrap(new FakeRequest(), 1024));
        MutableValue value = new MutableValue();
        Recorder.MethodScope call = Recorder.methodEnter("com.acme.Service", "change", "()V");
        String[] names = { "value" };
        Object[] values = { value };
        Recorder.line(call, 10, names, values);
        value.count = 2;
        value.items[0] = 2;
        Recorder.line(call, 11, names, values);
        Recorder.methodExit(call, value, null);
        value.count = 3;
        value.items[0] = 3;
        names[0] = "changedName";
        values[0] = null;
        Recorder.finish(request, new FakeResponse(), null);
        java.util.List<String> snapshots = Files.readAllLines(onlyRecording().resolve("snapshots.jsonl"));
        String first = snapshots.stream().filter(line -> line.contains("\"line\":10,")).findFirst().get();
        String second = snapshots.stream().filter(line -> line.contains("\"line\":11,")).findFirst().get();
        assertTrue(first.contains("\"count\":1"), first);
        assertTrue(first.contains("\"items\":[1]"), first);
        assertTrue(second.contains("\"count\":2"), second);
        assertTrue(first.contains("\"name\":\"value\""), first);
        String calls = readText(onlyRecording().resolve("calls.jsonl"));
        assertTrue(calls.contains("\"count\":2"), calls);
        assertFalse(calls.contains("\"count\":3"), calls);
    }

    public static final class MutableValue {
        public int count = 1;
        public int[] items = { 1 };
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Properties load(Path path) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
        }
        return properties;
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    public static final class FakeRequest {
        public String getMethod() { return "POST"; }
        public StringBuffer getRequestURL() { return new StringBuffer("http://localhost:8080/orders"); }
        public String getQueryString() { return "id=7"; }
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(Collections.singletonList("Content-Type"));
        }
        public Enumeration<String> getHeaders(String name) {
            return Collections.enumeration(Collections.singletonList("application/json"));
        }
    }

    public static final class FakeResponse {
        public int getStatus() { return 201; }
    }
}
