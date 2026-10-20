package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.*;
import java.nio.file.*;
import java.util.concurrent.*;

public class NativeHistoryPerformanceTest extends BasePlatformTestCase {
    public void testEventLimitLoadAndNativePositionPublicationRemainResponsive() throws Exception {
        Path directory = Files.createTempDirectory("native-history-performance");
        XDebugSession session = null;
        try {
            HistoryPerformanceTest.writeRecording(directory);
            long start = System.nanoTime();
            CompletableFuture<HistorySession> loading = CompletableFuture.supplyAsync(() -> {
                try { return HistorySession.load(directory); }
                catch (Exception failure) { throw new CompletionException(failure); }
            });
            boolean[] responsive = {false};
            javax.swing.SwingUtilities.invokeLater(() -> responsive[0] = true);
            await(() -> responsive[0], 2);
            await(loading::isDone, 20);
            HistorySession history = loading.get();
            double loadMs = (System.nanoTime() - start) / 1_000_000d;
            assertEquals(190000, history.index.all.size());
            long nativeStart = System.nanoTime();
            session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("Native performance", null,
                new XDebugProcessStarter() {
                    @Override public XDebugProcess start(XDebugSession value) { return new HistoryDebugProcess(value, history); }
                });
            XDebugSession active = session;
            await(() -> active.getSuspendContext() != null, 10);
            double firstPositionMs = (System.nanoTime() - nativeStart) / 1_000_000d;
            HistoryDebugProcess process = (HistoryDebugProcess) session.getDebugProcess();
            long jumpStart = System.nanoTime();
            for (int i = 0; i < 30; i++) {
                long id = 10001 + (i * 7919L % 190000);
                assertTrue(process.jump(id));
                await(() -> active.getSuspendContext() instanceof HistorySuspendContext context && context.snapshotId == id, 5);
            }
            double jumpMs = (System.nanoTime() - jumpStart) / 30_000_000d;
            process.transform(value -> value.filter("fixture.service", 20));
            await(() -> process.controller().copy().filterText().equals("fixture.service"), 10);
            // Cancelling a filter and navigating must prevent a late completion from overwriting the cursor.
            process.transform(value -> value.filter("missing", -1));
            assertTrue(process.jump(150001));
            await(() -> active.getSuspendContext() instanceof HistorySuspendContext context && context.snapshotId == 150001, 5);
            assertEquals(150001, process.controller().view().cursor().snapshotId);
            System.out.printf("NATIVE_HISTORY_PERF: events=200000 snapshots=190000 loadMs=%.1f firstContextMs=%.1f meanJumpMs=%.1f heapUsedMiB=%.1f%n",
                loadMs, firstPositionMs, jumpMs, java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576d);
            session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertNull(process.controller().copy());
        } finally {
            if (session != null) {
                session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor());
            }
            try (var files = Files.walk(directory)) { for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    private static void await(java.util.function.BooleanSupplier ready, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Native history operation timed out");
    }
}
