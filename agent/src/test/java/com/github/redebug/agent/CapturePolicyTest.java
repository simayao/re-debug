package com.github.redebug.agent;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

class CapturePolicyTest {
    @TempDir Path output;
    private static String encode(String text) { return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }

    @Test void methodModeAndExclusionsPreserveRealTransformedMethodResults() throws Exception {
        AgentConfig config = AgentConfig.parse("output64=" + encode(output.toString()) + ";include64=" + encode("fixture")
            + ";captureMode=methods;includeMethods64=" + encode("*#handled"));
        byte[] source;
        try (InputStream input = getClass().getResourceAsStream("/fixture/FailureIsolationFixture.class")) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(); byte[] bytes = new byte[4096]; int n;
            while ((n = input.read(bytes)) != -1) buffer.write(bytes, 0, n);
            source = buffer.toByteArray();
        }
        class Loader extends ClassLoader {
            Loader() { super(CapturePolicyTest.class.getClassLoader()); }
            Class<?> define(byte[] bytes) { return defineClass("fixture.FailureIsolationFixture", bytes, 0, bytes.length); }
        }
        Loader loader = new Loader();
        byte[] enhanced = new LineTraceTransformer(config).transform(loader, "fixture/FailureIsolationFixture", null, null, source);
        assertNotNull(enhanced);
        Class<?> type = loader.define(enhanced);
        Recorder.initialize(config); assertTrue(Recorder.armNext());
        Recorder.RequestScope request = Recorder.beginRequest(new RecorderTest.FakeRequest());
        try { assertEquals(9, type.getMethod("handled").invoke(null)); }
        finally { Recorder.finish(request, null, null); InstrumentationProbeSupport.assertIdle(); Recorder.disarm(); }
        Path recording = Paths.get(Recorder.lastRecording());
        assertEquals(0, Files.size(recording.resolve("snapshots.jsonl")));
        List<String> calls = Files.readAllLines(recording.resolve("calls.jsonl"));
        assertEquals(2, calls.size());
        for (String call : calls) assertTrue(call.contains("\"methodName\":\"handled\""));
        assertEquals(0, Recorder.bufferedBytes());
    }

    @Test void samplesLineVisitsButKeepsMethodEntryAndFinalCallEvent() throws Exception {
        Recorder.initialize(AgentConfig.parse("output64=" + encode(output.toString()) + ";lineSnapshotInterval=3"));
        assertTrue(Recorder.armNext()); Recorder.RequestScope request = Recorder.beginRequest(new RecorderTest.FakeRequest());
        try {
            Recorder.MethodScope scope = Recorder.methodEnter("app.Service", "run", "()V");
            for (int i = 0; i < 10; i++) Recorder.line(scope, i, new String[]{"i"}, new Object[]{i});
            Recorder.methodExit(scope, null);
        } finally { Recorder.finish(request, null, null); InstrumentationProbeSupport.assertIdle(); Recorder.disarm(); }
        Path recording = Paths.get(Recorder.lastRecording());
        List<String> snapshots = Files.readAllLines(recording.resolve("snapshots.jsonl"));
        assertEquals(5, snapshots.size()); // entry + visits 0, 3, 6, 9
        assertEquals(2, Files.readAllLines(recording.resolve("calls.jsonl")).size());
    }

    @Test void excludesOverrideIncludesAndWildcardsMatchClassAndMethod() {
        AgentConfig config = AgentConfig.parse("includeMethods64=" + encode("app.order.*#get*,app.Other#run")
            + ";excludeMethods64=" + encode("*#getSecret"));
        assertTrue(config.includesMethod("app.order.Service", "getOrder"));
        assertFalse(config.includesMethod("app.order.Service", "getSecret"));
        assertFalse(config.includesMethod("app.payment.Service", "getOrder"));
        assertTrue(config.includesMethod("app.Other", "run"));
    }

    @Test void extractsExistingTraceIdentityWithoutUsingRedactedOrInvalidValues() {
        String trace = "0123456789abcdef0123456789abcdef";
        assertEquals(trace, Recorder.RecordingWriter.correlationId(Collections.singletonMap("Traceparent", Collections.singletonList("00-" + trace + "-0123456789abcdef-01"))));
        assertEquals("", Recorder.RecordingWriter.correlationId(Collections.singletonMap("X-Request-ID", Collections.singletonList("<redacted>"))));
        assertEquals("", Recorder.RecordingWriter.correlationId(Collections.singletonMap("traceparent", Collections.singletonList("00-00000000000000000000000000000000-0123456789abcdef-01"))));
        assertEquals("order-123", Recorder.RecordingWriter.correlationId(Collections.singletonMap("X-Correlation-ID", Collections.singletonList("order-123"))));
    }
}
