package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

class ContinuousRecordingTest {
    @TempDir Path output;

    private void configure(int capacity) {
        Recorder.disarm();
        assertEquals(0, Recorder.inFlight());
        Recorder.initialize(AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8))
            + ";admissionPolicy=wait;maxConcurrentRecordings=" + capacity));
    }

    @Test void capturesOverlappingRequestsAndAsyncChildrenWithoutMixingValuesAndDrainsOnStop() throws Exception {
        configure(64);
        int count = 24;
        ExecutorService requests = Executors.newFixedThreadPool(count), async = Executors.newFixedThreadPool(count);
        CountDownLatch entered = new CountDownLatch(count), finishRequests = new CountDownLatch(1), finishAsync = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>(), children = Collections.synchronizedList(new ArrayList<Future<?>>());
        long completedBefore = Recorder.completedRecordings();
        assertTrue(Recorder.startContinuous(RequestFilter.ANY));
        try {
            for (int i = 0; i < count; i++) {
                final int id = i;
                tasks.add(requests.submit(() -> {
                    Recorder.RequestScope request = Recorder.beginRequest(new Request(id));
                    assertTrue(Recorder.isActive());
                    Recorder.MethodScope parent = Recorder.methodEnter("app.Request" + id, "handle", "()V");
                    Recorder.line(parent, 10, new String[]{"requestId"}, new Object[]{id});
                    Recorder.AsyncToken token = Recorder.captureAsync();
                    children.add(async.submit(() -> {
                        awaitLatch(finishAsync);
                        Recorder.AsyncScope scope = Recorder.resumeAsync(token);
                        try {
                            Recorder.MethodScope call = Recorder.methodEnter("app.Request" + id, "async", "()V");
                            Recorder.line(call, 20, new String[]{"requestId"}, new Object[]{id});
                            Recorder.methodExit(call, null);
                        } finally { Recorder.closeAsync(scope); }
                    }));
                    entered.countDown(); awaitLatch(finishRequests);
                    Recorder.methodExit(parent, null);
                    Recorder.finish(request, new RecorderTest.FakeResponse(), null);
                    assertFalse(Recorder.isActive());
                }));
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(count, Recorder.inFlight());
            assertFalse(Recorder.armNext());
            Recorder.disarm();
            assertFalse(Recorder.startContinuous(RequestFilter.ANY));
            assertEquals("recording", Recorder.status());
            finishRequests.countDown();
            for (Future<?> task : tasks) task.get(5, TimeUnit.SECONDS);
            assertEquals(count, Recorder.pendingAsync());
            assertEquals("waiting", Recorder.status());
            assertEquals(count, Recorder.inFlight());
            Recorder.finish(Recorder.beginRequest(new Request(999)), null, null);
            assertFalse(Recorder.isActive());
            finishAsync.countDown();
            for (Future<?> child : children) child.get(5, TimeUnit.SECONDS);
            await(() -> Recorder.inFlight() == 0);
            assertEquals("idle", Recorder.status());
            assertEquals(completedBefore + count, Recorder.completedRecordings());
            List<Path> files;
            try (java.util.stream.Stream<Path> paths = Files.list(output)) { files = paths.filter(Files::isDirectory).collect(java.util.stream.Collectors.toList()); }
            assertEquals(count, files.size());
            Set<String> ids = new HashSet<>();
            for (Path directory : files) {
                Properties metadata = new Properties();
                try (java.io.InputStream input = Files.newInputStream(directory.resolve("metadata.properties"))) { metadata.load(input); }
                String url = metadata.getProperty("request.url");
                String id = url.substring(url.lastIndexOf('/') + 1);
                assertTrue(ids.add(id));
                String calls = new String(Files.readAllBytes(directory.resolve("calls.jsonl")), StandardCharsets.UTF_8);
                assertTrue(calls.contains("\"methodName\":\"async\""));
                assertEquals(4, calls.split("\\n").length);
                for (String call : calls.split("\\n")) assertTrue(call.contains("\"className\":\"app.Request" + id + "\""));
                String snapshots = new String(Files.readAllBytes(directory.resolve("snapshots.jsonl")), StandardCharsets.UTF_8);
                assertEquals(4, snapshots.split("\\n").length);
                int capturedValues = 0;
                for (String snapshot : snapshots.split("\\n")) if (snapshot.contains("\"name\":\"requestId\"")) {
                    capturedValues++;
                    assertTrue(snapshot.contains("\"value\":" + id + "}"));
                }
                assertEquals(2, capturedValues);
                for (String call : calls.split("\\n")) if (call.contains("\"methodName\":\"async\""))
                    assertFalse(call.contains("\"parentCallId\":0,"));
            }
        } finally {
            Recorder.disarm(); finishRequests.countDown(); finishAsync.countDown();
            requests.shutdown(); async.shutdown();
            requests.awaitTermination(5, TimeUnit.SECONDS); async.awaitTermination(5, TimeUnit.SECONDS);
            await(() -> Recorder.inFlight() == 0);
        }
    }

    @Test void backpressureWaitsForCapacityRatherThanDroppingMatchingRequests() throws Exception {
        configure(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        assertTrue(Recorder.startContinuous(new RequestFilter("POST", "/orders/1", "", "")));
        Recorder.finish(Recorder.beginRequest(new Request(2)), null, null);
        assertEquals(0, Recorder.inFlight());
        Recorder.RequestScope first = Recorder.beginRequest(new Request(1));
        CountDownLatch starting = new CountDownLatch(1);
        Future<?> second = pool.submit(() -> {
            starting.countDown();
            Recorder.RequestScope request = Recorder.beginRequest(new Request(1));
            assertTrue(Recorder.isActive());
            Recorder.finish(request, null, null);
        });
        try {
            assertTrue(starting.await(2, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> second.get(150, TimeUnit.MILLISECONDS));
            Recorder.finish(first, null, null);
            second.get(5, TimeUnit.SECONDS);
            await(() -> Recorder.inFlight() == 0);
            assertEquals("continuous", Recorder.status());
            Recorder.disarm();
            try (java.util.stream.Stream<Path> paths = Files.list(output)) { assertEquals(2, paths.count()); }
        } finally { Recorder.finish(first, null, null); Recorder.disarm(); pool.shutdownNow(); await(() -> Recorder.inFlight() == 0); }
    }

    @Test void stopReleasesRequestsWaitingForAdmissionWithoutCancellingActiveRecording() throws Exception {
        configure(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        assertTrue(Recorder.startContinuous(RequestFilter.ANY));
        Recorder.RequestScope first = Recorder.beginRequest(new Request(1));
        Future<?> waiting = pool.submit(() -> {
            Recorder.RequestScope request = Recorder.beginRequest(new Request(2));
            assertFalse(Recorder.isActive());
            Recorder.finish(request, null, null);
        });
        try {
            assertThrows(TimeoutException.class, () -> waiting.get(150, TimeUnit.MILLISECONDS));
            Recorder.disarm(); waiting.get(2, TimeUnit.SECONDS);
            assertEquals(1, Recorder.inFlight());
            Recorder.finish(first, null, null);
            await(() -> Recorder.inFlight() == 0);
            assertEquals("idle", Recorder.status());
            try (java.util.stream.Stream<Path> paths = Files.list(output)) { assertEquals(1, paths.count()); }
        } finally { Recorder.finish(first, null, null); Recorder.disarm(); pool.shutdownNow(); await(() -> Recorder.inFlight() == 0); }
    }

    @Test void diskFailureStopsContinuousAdmissionAndReleasesEveryRecording() throws Exception {
        configure(4);
        Path blocked = output.resolve("not-a-directory");
        Files.write(blocked, new byte[]{1});
        Recorder.initialize(AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(blocked.toString().getBytes(StandardCharsets.UTF_8))));
        assertTrue(Recorder.startContinuous(RequestFilter.ANY));
        long failuresBefore = Recorder.failedRecordings();
        Recorder.RequestScope first = Recorder.beginRequest(new Request(1));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> second = pool.submit(() -> {
            Recorder.RequestScope request = Recorder.beginRequest(new Request(2));
            assertTrue(Recorder.isActive()); entered.countDown(); awaitLatch(release);
            Recorder.finish(request, null, null);
        });
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            Recorder.finish(first, null, null);
            await(() -> Recorder.failedRecordings() == failuresBefore + 1 && Recorder.inFlight() == 1);
            assertEquals("recording", Recorder.status());
            Recorder.finish(Recorder.beginRequest(new Request(3)), null, null);
            assertFalse(Recorder.isActive());
            release.countDown(); second.get(5, TimeUnit.SECONDS);
            await(() -> Recorder.inFlight() == 0);
            assertEquals(failuresBefore + 2, Recorder.failedRecordings());
            assertEquals("failed", Recorder.status());
            assertFalse(Recorder.lastError().isEmpty());
        } finally {
            release.countDown(); Recorder.finish(first, null, null); Recorder.disarm();
            pool.shutdown(); pool.awaitTermination(5, TimeUnit.SECONDS); await(() -> Recorder.inFlight() == 0);
            Recorder.disarm();
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "recordings did not drain: " + Recorder.status());
    }
    public static final class Request {
        private final int id;
        public Request(int id) { this.id = id; }
        public String getMethod() { return "POST"; }
        public String getRequestURI() { return "/orders/" + id; }
        public StringBuffer getRequestURL() { return new StringBuffer("http://localhost/orders/" + id); }
        public String getQueryString() { return null; }
        public Enumeration<String> getHeaderNames() { return Collections.enumeration(Collections.<String>emptyList()); }
    }
}
