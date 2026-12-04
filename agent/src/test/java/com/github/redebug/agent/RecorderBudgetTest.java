package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

final class RecorderBudgetTest {
    @TempDir Path output;
    private Recorder.RequestScope activeRequest;

    @org.junit.jupiter.api.AfterEach void cleanup() {
        if (activeRequest != null) Recorder.finish(activeRequest, new RecorderTest.FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();
        Recorder.disarm();
    }

    private Recorder.RequestScope begin(String options) {
        Recorder.initialize(AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8)) + ";" + options));
        assertTrue(Recorder.armNext(), Recorder.status());
        activeRequest = Recorder.beginRequest(new RecorderTest.FakeRequest());
        return activeRequest;
    }

    private Path finish(Recorder.RequestScope request) {
        Recorder.finish(request, new RecorderTest.FakeResponse(), null);
        InstrumentationProbeSupport.assertIdle();
        return Paths.get(Recorder.lastRecording());
    }

    @Test void mixedEventsShareOneCountAndExhaustionStopsCapture() throws Exception {
        Recorder.RequestScope request = begin("maxEvents=1000");
        Recorder.MethodScope call = Recorder.methodEnter("app.Service", "run", "()V");
        for (int i = 0; i < 700; i++) {
            Recorder.line(call, i, new String[]{"i"}, new Object[]{i});
            Recorder.interaction("TIME", Collections.singletonMap("value", "1"));
        }
        assertFalse(Recorder.isTracing());
        assertFalse(Recorder.isCapturing(call));
        assertNull(Recorder.methodEnter("app.Service", "afterLimit", "()V"));
        Recorder.methodExit(call, null);
        Path path = finish(request);
        long count = 0;
        for (String file : Arrays.asList("calls.jsonl", "snapshots.jsonl", "interactions.jsonl")) {
            count += Files.readAllLines(path.resolve(file)).size();
        }
        assertEquals(1000, count);
        assertTrue(text(path, "recording.json").contains("maxEvents"));
    }

    @Test void largeUnicodeSnapshotsUseActualBytesAndPublishedArtifactStaysWithinBudget() throws Exception {
        Recorder.RequestScope request = begin("maxRecordingBytes=1048576;stackMode=full");
        Recorder.MethodScope call = Recorder.methodEnter("app.Service", "run", "()V");
        String[] large = new String[8];
        Arrays.fill(large, String.join("", Collections.nCopies(4096, "汉")));
        for (int i = 0; i < 2000 && Recorder.isTracing(); i++) Recorder.line(call, i, new String[]{"large"}, new Object[]{large});
        assertFalse(Recorder.isTracing());
        Recorder.methodExit(call, null);
        Path path = finish(request);
        assertTrue(text(path, "recording.json").contains("maxRecordingBytes"));
        long size = 0;
        try (java.util.stream.Stream<Path> files = Files.list(path)) {
            for (Path file : (Iterable<Path>) files::iterator) size += Files.size(file);
        }
        assertTrue(size <= 1048576, "artifact bytes: " + size);
        assertTrue(text(path, "snapshots.jsonl").contains("汉"));
        long eventBytes = 0;
        for (String file : Arrays.asList("calls.jsonl", "trace.jsonl", "snapshots.jsonl", "interactions.jsonl")) {
            eventBytes += Files.size(path.resolve(file));
        }
        assertTrue(text(path, "recording.json").contains("\"encodedEventBytes\":" + eventBytes + ","));
        assertArrayEquals(Files.readAllBytes(path.resolve("calls.jsonl")), Files.readAllBytes(path.resolve("trace.jsonl")));
    }

    @Test void interactionPayloadConsumesByteBudget() throws Exception {
        Recorder.RequestScope request = begin("maxRecordingBytes=1048576");
        String value = String.join("", Collections.nCopies(4096, "汉"));
        for (int i = 0; i < 1000; i++) Recorder.interaction("SQL", Collections.singletonMap("sql", value));
        assertFalse(Recorder.isTracing());
        Path path = finish(request);
        assertTrue(text(path, "recording.json").contains("maxRecordingBytes"));
        assertTrue(Files.size(path.resolve("interactions.jsonl")) <= 524288);
    }

    @Test void inactiveRequestsDoNotInspectOrWrapRequest() {
        CountingRequest request = new CountingRequest();
        Recorder.RequestScope scope = Recorder.beginRequest(request);
        assertSame(request, scope.wrappedRequest(request));
        assertEquals(0, request.inspections);
    }

    @Test void slowWriterDoesNotBlockRequestCompletionOrPublishEarly() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        assertTrue(Recorder.WRITER.submit(() -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }));
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        Recorder.RequestScope request = begin("");
        String previous = Recorder.lastRecording();
        try {
            Recorder.finish(request, new RecorderTest.FakeResponse(), null);
            assertEquals("writing", Recorder.status());
            assertFalse(Recorder.isActive());
            assertEquals(previous, Recorder.lastRecording());
            assertFalse(Recorder.armNext());
            try (java.util.stream.Stream<Path> files = Files.list(output)) { assertEquals(0, files.count()); }
        } finally { release.countDown(); InstrumentationProbeSupport.assertIdle(); }
        assertTrue(Paths.get(Recorder.lastRecording()).startsWith(output));
    }

    @Test void oversizedRequestMetadataAndFailureDetailsRemainBoundedAndVisible() throws Exception {
        Recorder.initialize(AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8)) + ";maxRecordingBytes=1048576"));
        assertTrue(Recorder.armNext());
        activeRequest = Recorder.beginRequest(new OversizedRequest());
        RuntimeException failure = new RuntimeException(String.join("", Collections.nCopies(20000, "汉")));
        Recorder.finish(activeRequest, new RecorderTest.FakeResponse(), failure);
        InstrumentationProbeSupport.assertIdle();
        Path path = Paths.get(Recorder.lastRecording());
        assertTrue(text(path, "recording.json").contains("requestMetadata"));
        assertTrue(text(path, "recording.json").contains("failureDetails"));
        Properties metadata = new Properties();
        try (java.io.InputStream input = Files.newInputStream(path.resolve("metadata.properties"))) { metadata.load(input); }
        assertEquals("true", metadata.getProperty("request.metadata.truncated"));
        assertTrue(Files.size(path.resolve("failure.txt")) < 100000);
        long size = 0;
        try (java.util.stream.Stream<Path> files = Files.list(path)) {
            for (Path file : (Iterable<Path>) files::iterator) size += Files.size(file);
        }
        assertTrue(size <= 1048576);
    }

    public static final class OversizedRequest {
        public String getMethod() { return "GET"; }
        public StringBuffer getRequestURL() { return new StringBuffer("http://localhost/" + String.join("", Collections.nCopies(20000, "汉"))); }
        public String getQueryString() { return ""; }
        public Enumeration<String> getHeaderNames() { return Collections.enumeration(Collections.singletonList("X-Large")); }
        public Enumeration<String> getHeaders(String name) { return Collections.enumeration(Collections.nCopies(1000, String.join("", Collections.nCopies(1000, "汉")))); }
    }

    public static final class CountingRequest {
        int inspections;
        public String getMethod() { inspections++; return "GET"; }
    }

    @Test void fullWriterQueueFailsVisiblyAndPreservesLastSuccess() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), drained = new CountDownLatch(1);
        assertTrue(Recorder.WRITER.submit(() -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }));
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        for (int i = 0; i < 1023; i++) assertTrue(Recorder.WRITER.submit(() -> {}));
        assertTrue(Recorder.WRITER.submit(drained::countDown));
        Recorder.RequestScope request = begin("");
        String previous = Recorder.lastRecording();
        try {
            Recorder.finish(request, new RecorderTest.FakeResponse(), null);
            assertEquals("failed", Recorder.status());
            assertTrue(Recorder.lastError().contains("queue"));
            assertEquals(previous, Recorder.lastRecording());
            try (java.util.stream.Stream<Path> files = Files.list(output)) { assertEquals(0, files.count()); }
            Recorder.disarm();
            assertEquals("idle", Recorder.status());
        } finally { release.countDown(); assertTrue(drained.await(2, TimeUnit.SECONDS)); }
    }

    private static String text(Path path, String file) throws Exception {
        return new String(Files.readAllBytes(path.resolve(file)), StandardCharsets.UTF_8);
    }
}
