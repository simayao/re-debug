package com.github.redebug.agent;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

final class RecorderAsyncTest {
    @TempDir Path output;
    private Recorder.RequestScope request;

    @BeforeEach void begin() {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(output.toString().getBytes(StandardCharsets.UTF_8));
        Recorder.initialize(AgentConfig.parse("output64=" + encoded + ";asyncWaitMillis=1000;maxAsyncTasks=2"));
        assertTrue(Recorder.armNext(), Recorder.status());
        request = Recorder.begin(RequestCapture.wrap(new RecorderTest.FakeRequest(), 1024));
    }

    @AfterEach void cleanup() throws Exception {
        Recorder.finish(request, new RecorderTest.FakeResponse(), null);
        awaitIdle();
        Recorder.disarm();
    }

    @Test void rejectedSubmissionSettlesAndPreservesTheRejection() throws Exception {
        RejectedExecutionException rejection = new RejectedExecutionException("rejected");
        assertSame(rejection, assertThrows(RejectedExecutionException.class,
            () -> AsyncContext.execute(task -> { throw rejection; }, () -> {})));
        finish();
        assertTrue(Files.isRegularFile(recording().resolve("recording.json")));
        assertTrue(text("recording.json").contains("\"rejected\":1"));
    }

    @Test void cancelledQueuedFutureSettlesWithoutRunningBusinessCode() throws Exception {
        QueueExecutor executor = new QueueExecutor();
        AtomicInteger executions = new AtomicInteger();
        Future<?> future = AsyncContext.submit(executor, executions::incrementAndGet);
        assertTrue(future.cancel(false));
        finish();
        assertEquals(0, executions.get());
        assertTrue(text("recording.json").contains("\"cancelled\":1"));
        executor.tasks.remove().run();
        assertEquals(0, executions.get());
    }

    @Test void inlineExecutionRestoresParentStackAndSnapshot() throws Exception {
        Recorder.MethodScope parent = Recorder.methodEnter("app.Parent", "request", "()V");
        Recorder.line(parent, 10, new String[] { "parent" }, new Object[] { 1 });
        AsyncContext.execute(Runnable::run, () -> {
            Recorder.MethodScope child = Recorder.methodEnter("app.Child", "inline", "()V");
            Recorder.line(child, 20, new String[0], new Object[0]);
            Recorder.methodExit(child, null);
        });
        Recorder.interaction("AFTER_INLINE", Collections.emptyMap());
        Recorder.MethodScope sibling = Recorder.methodEnter("app.Sibling", "after", "()V");
        Recorder.methodExit(sibling, null);
        Recorder.methodExit(parent, null);
        finish();
        String siblingCall = Files.readAllLines(recording().resolve("calls.jsonl")).stream()
            .filter(line -> line.contains("app.Sibling") && line.contains("CALL_START")).findFirst().get();
        assertTrue(siblingCall.contains("\"parentCallId\":1,"), siblingCall);
        assertTrue(text("interactions.jsonl").contains("\"callId\":1,\"snapshotId\":3,"));
    }

    @Test void repeatedWrappingDoesNotRegisterAnotherTask() throws Exception {
        Runnable task = AsyncContext.wrap(() -> {});
        assertSame(task, AsyncContext.wrap(task));
        task.run();
        task.run();
        finish();
        assertEquals("idle", Recorder.status());
    }

    @Test void waitingStateRejectsAnotherRecordingUntilCompletion() throws Exception {
        Runnable task = AsyncContext.wrap(() -> {});
        finish();
        assertEquals("waiting", Recorder.status());
        assertFalse(Recorder.armNext());
        task.run();
        InstrumentationProbeSupport.awaitPublication();
        assertEquals("idle", Recorder.status());
        assertTrue(Files.isRegularFile(recording().resolve("recording.json")));
    }

    @Test void timedOutRecordingPublishesAndLateWorkDoesNotChangeOrJoinNewRecordings() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        Runnable late = AsyncContext.wrap(() -> {
            executions.incrementAndGet();
            Recorder.MethodScope call = Recorder.methodEnter("app.Late", "run", "()V");
            Recorder.methodExit(call, null);
        });
        finish();
        awaitIdle();
        Path old = recording();
        byte[] original = Files.readAllBytes(old.resolve("calls.jsonl"));
        assertTrue(new String(Files.readAllBytes(old.resolve("recording.json")), StandardCharsets.UTF_8)
            .contains("asyncTimeout"));
        assertTrue(Recorder.armNext());
        request = Recorder.begin(RequestCapture.wrap(new RecorderTest.FakeRequest(), 1024));
        late.run();
        assertTrue(Recorder.isActive());
        Recorder.MethodScope after = Recorder.methodEnter("app.Current", "run", "()V");
        Recorder.methodExit(after, null);
        finish();
        assertEquals(1, executions.get());
        assertArrayEquals(original, Files.readAllBytes(old.resolve("calls.jsonl")));
        assertFalse(text("calls.jsonl").contains("app.Late"));
        assertTrue(text("calls.jsonl").contains("app.Current"));
    }

    @Test void cancelledCompletableFutureSettlesQueuedWork() throws Exception {
        QueueExecutor executor = new QueueExecutor();
        AtomicInteger executions = new AtomicInteger();
        CompletableFuture<Integer> future = AsyncContext.supplyAsync(executions::incrementAndGet, executor);
        assertTrue(future.cancel(false));
        finish();
        assertTrue(text("recording.json").contains("\"cancelled\":1"));
        executor.tasks.remove().run();
        assertEquals(0, executions.get());
    }

    @Test void rejectedSubmitAndCompletableFutureDoNotLeakTasks() throws Exception {
        QueueExecutor executor = new QueueExecutor();
        executor.shutdown();
        assertThrows(RejectedExecutionException.class, () -> AsyncContext.submit(executor, (Callable<Integer>) () -> 1));
        assertThrows(RejectedExecutionException.class, () -> AsyncContext.runAsync(() -> {}, executor));
        finish();
        assertTrue(text("recording.json").contains("\"rejected\":2"));
    }

    @Test void pendingTaskLimitPublishesExplicitPartialRecording() throws Exception {
        Runnable first = AsyncContext.wrap(() -> {});
        Runnable second = AsyncContext.wrap(() -> {});
        AtomicInteger executed = new AtomicInteger();
        Runnable dropped = executed::incrementAndGet;
        assertSame(dropped, AsyncContext.wrap(dropped));
        dropped.run();
        finish();
        first.run(); second.run();
        assertEquals(1, executed.get());
        assertTrue(text("recording.json").contains("maxAsyncTasks"));
        assertTrue(text("recording.json").contains("\"dropped\":1"));
    }

    @Test void runningFutureCancellationWaitsForBodyAndCleansReusedWorkerThread() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        try {
            Future<?> task = AsyncContext.submit(executor, (Callable<Void>) () -> {
                Recorder.MethodScope call = Recorder.methodEnter("app.Worker", "run", "()V");
                started.countDown();
                try { assertTrue(release.await(2, TimeUnit.SECONDS)); }
                finally { Recorder.methodExit(call, null); }
                return null;
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            assertTrue(task.cancel(false));
            finish();
            assertEquals("waiting", Recorder.status());
            assertEquals(1, Recorder.pendingAsync());
            assertFalse(Recorder.armNext());
            release.countDown();
            assertFalse(executor.submit(Recorder::isActive).get(1, TimeUnit.SECONDS));
            awaitIdle();
            assertTrue(text("calls.jsonl").contains("CALL_END"));
            assertTrue(text("recording.json").contains("\"cancelled\":1"));
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS)); }
    }

    @Test void exceptionalInlineTasksRestoreContextAndSettle() throws Exception {
        Recorder.MethodScope parent = Recorder.methodEnter("app.Parent", "run", "()V");
        IllegalStateException failure = new IllegalStateException("business failure");
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> AsyncContext.execute(Runnable::run, () -> { throw failure; })));
        assertTrue(Recorder.isActive());
        Recorder.methodExit(parent, null);
        finish();
        assertEquals("idle", Recorder.status());
    }

    @Test void writeFailureIsVisibleAndCanBeAcknowledgedWithoutChangingLastSuccess() throws Exception {
        finish();
        String previous = Recorder.lastRecording();
        Path blocked = output.resolve("blocked");
        Files.write(blocked, new byte[] { 1 });
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(blocked.toString().getBytes(StandardCharsets.UTF_8));
        Recorder.initialize(AgentConfig.parse("output64=" + encoded));
        assertTrue(Recorder.armNext());
        request = Recorder.begin(RequestCapture.wrap(new RecorderTest.FakeRequest(), 1024));
        finish();
        assertEquals("failed", Recorder.status());
        assertFalse(Recorder.lastError().isEmpty());
        assertEquals(previous, Recorder.lastRecording());
        assertFalse(Recorder.armNext());
        Recorder.disarm();
        assertEquals("idle", Recorder.status());
    }

    @Test void runningTaskTimeoutFreezesArtifactAndDoesNotStopBusinessWork() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger executed = new AtomicInteger();
        try {
            Future<?> future = AsyncContext.submit(executor, (Callable<Void>) () -> {
                Recorder.MethodScope call = Recorder.methodEnter("app.Slow", "run", "()V");
                started.countDown();
                try { assertTrue(release.await(3, TimeUnit.SECONDS)); executed.incrementAndGet(); }
                finally { Recorder.methodExit(call, null); }
                return null;
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            finish();
            awaitIdle();
            byte[] before = Files.readAllBytes(recording().resolve("calls.jsonl"));
            assertTrue(text("recording.json").contains("\"timedOut\":1"));
            release.countDown();
            future.get(1, TimeUnit.SECONDS);
            assertEquals(1, executed.get());
            assertArrayEquals(before, Files.readAllBytes(recording().resolve("calls.jsonl")));
            assertEquals(0, Recorder.pendingAsync());
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS)); }
    }

    @Test void racingCancellationAndExecutionNeverDoubleSettles() throws Exception {
        QueueExecutor executor = new QueueExecutor();
        for (int i = 0; i < 16; i++) {
            Future<?> future = AsyncContext.submit(executor, (Runnable) () -> {});
            Thread worker = new Thread(executor.tasks.remove());
            worker.start();
            future.cancel(false);
            worker.join(1000);
            assertFalse(worker.isAlive());
            assertEquals(0, Recorder.pendingAsync());
        }
        finish();
        assertEquals("idle", Recorder.status());
        assertTrue(text("recording.json").contains("\"timedOut\":0"));
    }

    private void finish() { Recorder.finish(request, new RecorderTest.FakeResponse(), null); InstrumentationProbeSupport.awaitPublication(); }
    private Path recording() { InstrumentationProbeSupport.awaitPublication(); return Paths.get(Recorder.lastRecording()); }
    private String text(String file) throws Exception {
        assertTrue(recording().startsWith(output), "no recording published in this test");
        return new String(Files.readAllBytes(recording().resolve(file)), StandardCharsets.UTF_8);
    }
    private void awaitIdle() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!"idle".equals(Recorder.status()) && System.nanoTime() < deadline) Thread.sleep(5);
        assertEquals("idle", Recorder.status());
    }

    static final class QueueExecutor extends AbstractExecutorService {
        final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean shutdown;
        public void execute(Runnable task) { if (shutdown) throw new RejectedExecutionException(); tasks.add(task); }
        public void shutdown() { shutdown = true; }
        public List<Runnable> shutdownNow() { shutdown = true; List<Runnable> result = new ArrayList<>(tasks); tasks.clear(); return result; }
        public boolean isShutdown() { return shutdown; }
        public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
        public boolean awaitTermination(long time, TimeUnit unit) { return isTerminated(); }
    }
}
