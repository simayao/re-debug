package com.github.redebug.agent;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class RecordingResourceTest {
    @TempDir Path output;
    Recorder.RequestScope first;

    private void configure(String options) {
        Recorder.disarm();
        assertEquals(0, Recorder.inFlight());
        Recorder.initialize(AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(StandardCharsets.UTF_8)) + ";maxConcurrentRecordings=1;" + options));
        assertTrue(Recorder.startContinuous(RequestFilter.ANY));
    }

    @AfterEach void drain() {
        Recorder.disarm();
        Recorder.finish(first, null, null);
        awaitDrain();
        assertEquals(0, Recorder.bufferedBytes());
        assertEquals(0, Recorder.waitingAdmissions());
        Recorder.disarm();
    }

    private static void awaitDrain() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Recorder.inFlight() != 0 && System.nanoTime() < deadline) {
            try { Thread.sleep(5); } catch (InterruptedException failure) { throw new AssertionError(failure); }
        }
        assertEquals(0, Recorder.inFlight());
    }

    @Test void slowServletMetadataReservesCapacityWithoutHoldingTheControlLock() throws Exception {
        configure("maxConcurrentRecordings=2");
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> slow = pool.submit(() -> {
                Recorder.RequestScope scope = Recorder.beginRequest(new Object() {
                    public String getMethod() throws InterruptedException {
                        entered.countDown();
                        release.await(5, TimeUnit.SECONDS);
                        return "GET";
                    }
                });
                try { assertTrue(Recorder.isActive()); }
                finally { Recorder.finish(scope, null, null); }
            });
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            pool.submit(() -> {
                assertEquals(1, Recorder.inFlight());
                Recorder.RequestScope other = Recorder.beginRequest(new RecorderTest.FakeRequest());
                try { assertTrue(Recorder.isActive()); assertEquals(2, Recorder.inFlight()); }
                finally { Recorder.finish(other, null, null); }
                Recorder.disarm();
                assertFalse(Recorder.armNext());
            }).get(2, TimeUnit.SECONDS);
            release.countDown();
            slow.get(2, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test void skipPolicyDoesNotWaitForSlowRecording() throws Exception {
        configure("");
        first = Recorder.beginRequest(new RecorderTest.FakeRequest());
        long before = Recorder.skippedAdmissions();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                Recorder.RequestScope ignored = Recorder.beginRequest(new RecorderTest.FakeRequest());
                assertFalse(Recorder.isActive()); Recorder.finish(ignored, null, null);
            }).get(1, TimeUnit.SECONDS);
            assertEquals(before + 1, Recorder.skippedAdmissions());
            assertEquals(1, Recorder.inFlight());
        } finally { pool.shutdownNow(); }
    }

    @Test void boundedWaitLetsBusinessRequestProceedAndCountsTimeout() throws Exception {
        configure("admissionPolicy=wait;admissionWaitMillis=80");
        first = Recorder.beginRequest(new RecorderTest.FakeRequest());
        long before = Recorder.timedOutAdmissions();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                Recorder.RequestScope ignored = Recorder.beginRequest(new RecorderTest.FakeRequest());
                assertFalse(Recorder.isActive()); Recorder.finish(ignored, null, null);
            }).get(2, TimeUnit.SECONDS);
            assertEquals(before + 1, Recorder.timedOutAdmissions());
            assertEquals("continuous", Recorder.status());
        } finally { pool.shutdownNow(); }
    }

    @Test void processBudgetTruncatesCaptureAndReleasesAllReservationsAfterPublication() throws Exception {
        configure("maxBodyBytes=1024;maxBufferedBytes=1048576");
        first = Recorder.beginRequest(new RecorderTest.FakeRequest());
        Recorder.MethodScope call = Recorder.methodEnter("app.Service", "handle", "()V");
        String large = String.join("", java.util.Collections.nCopies(4096, "x"));
        for (int i = 0; i < 1000 && Recorder.isTracing(); i++)
            Recorder.line(call, i, new String[]{"text"}, new Object[]{large});
        assertFalse(Recorder.isTracing());
        assertTrue(Recorder.bufferedBytes() <= 1048576);
        assertFalse(Recorder.lastError().isEmpty());
        Recorder.methodExit(call, null); Recorder.finish(first, null, null);
        awaitDrain();
        assertEquals(0, Recorder.bufferedBytes());
        String manifest = new String(Files.readAllBytes(Paths.get(Recorder.lastRecording()).resolve("recording.json")), StandardCharsets.UTF_8);
        assertTrue(manifest.contains("maxBufferedBytes"));
    }

    @Test void lowDiskSpaceStopsAdmissionAndDoesNotPublishPartialDirectory() throws Exception {
        configure("minFreeDiskBytes=" + Long.MAX_VALUE);
        first = Recorder.beginRequest(new RecorderTest.FakeRequest());
        long failures = Recorder.failedRecordings();
        Recorder.finish(first, null, null);
        awaitDrain();
        assertEquals(failures + 1, Recorder.failedRecordings());
        assertTrue(Recorder.lastError().contains("minFreeDiskBytes"));
        assertEquals("failed", Recorder.status());
        try (java.util.stream.Stream<Path> files = Files.list(output)) { assertEquals(0, files.count()); }
    }

    @Test void processBudgetIsSharedByConcurrentRequestsRatherThanResetForEachRequest() throws Exception {
        configure("maxBodyBytes=1024;maxBufferedBytes=1048576;maxConcurrentRecordings=10");
        first = Recorder.beginRequest(new RecorderTest.FakeRequest());
        assertTrue(Recorder.isActive());
        long retained = Recorder.bufferedBytes();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                Recorder.RequestScope ignored = Recorder.beginRequest(new RecorderTest.FakeRequest());
                assertFalse(Recorder.isActive()); Recorder.finish(ignored, null, null);
            }).get(2, TimeUnit.SECONDS);
            assertEquals(1, Recorder.inFlight());
            assertEquals(retained, Recorder.bufferedBytes());
            assertTrue(Recorder.lastError().contains("maxBufferedBytes"));
        } finally { pool.shutdownNow(); }
    }

    @Test void resourceOptionsHaveSafeDefaultsAndBounds() {
        AgentConfig defaults = AgentConfig.parse(null);
        assertEquals(AgentConfig.AdmissionPolicy.SKIP, defaults.admissionPolicy);
        assertEquals(5000, defaults.admissionWaitMillis);
        assertEquals(512L * 1024 * 1024, defaults.maxBufferedBytes);
        assertEquals(0, defaults.retentionCount);
        AgentConfig bounds = AgentConfig.parse("admissionPolicy=skip;admissionWaitMillis=-1;maxBufferedBytes=0;retentionDays=999999");
        assertEquals(AgentConfig.AdmissionPolicy.SKIP, bounds.admissionPolicy);
        assertEquals(0, bounds.admissionWaitMillis);
        assertEquals(1048576, bounds.maxBufferedBytes);
        assertEquals(36500, bounds.retentionDays);
    }
}
