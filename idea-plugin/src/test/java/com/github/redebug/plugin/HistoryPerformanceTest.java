package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import javax.swing.*;
import java.io.BufferedWriter;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class HistoryPerformanceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void eventLimitRecordingLoadsOffTheEventThreadAndSupportsRandomJumps() throws Exception {
        Path p = temporary.newFolder().toPath();
        writeRecording(p);
        HistoryDebugPanel[] panel = new HistoryDebugPanel[1];
        CountDownLatch loaded = new CountDownLatch(1), eventThreadResponsive = new CountDownLatch(1);
        long start = System.nanoTime();
        long[] readyNanos = new long[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new HistoryDebugPanel(new HistoryDebugPanel.SourceNavigation() {
                    public String navigate(CallNode call, int line) { return "test source"; }
                    public void clear() {}
                }, ignored -> {});
                panel[0].open(p, trace -> {
                    readyNanos[0] = System.nanoTime() - start;
                    loaded.countDown();
                });
                SwingUtilities.invokeLater(eventThreadResponsive::countDown);
            });
            assertTrue("event thread blocked during load", eventThreadResponsive.await(2, TimeUnit.SECONDS));
            assertTrue("large history did not load", loaded.await(20, TimeUnit.SECONDS));
            long loadedNanos = readyNanos[0];
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(190000, panel[0].session().index.all.size());
                long firstJumpStart = System.nanoTime();
                panel[0].jump(150001);
                long firstJumpNanos = System.nanoTime() - firstJumpStart;
                assertEquals(150001, panel[0].session().cursor().snapshotId);
                Random random = new Random(42);
                long[] jumpNanos = new long[100];
                for (int i = 0; i < jumpNanos.length; i++) {
                    int snapshotId = 10001 + random.nextInt(190000);
                    long jumpStart = System.nanoTime();
                    panel[0].jump(snapshotId);
                    jumpNanos[i] = System.nanoTime() - jumpStart;
                    assertEquals(snapshotId, panel[0].session().cursor().snapshotId);
                }
                Arrays.sort(jumpNanos);
                System.out.printf("HISTORY_JUMP_PERF: firstJumpMs=%.3f randomJumpP95Ms=%.3f%n",
                    firstJumpNanos / 1_000_000d, jumpNanos[94] / 1_000_000d);
                panel[0].first(); panel[0].last();
                CallGraphCanvas graph = new CallGraphCanvas(); graph.setTrace(panel[0].session().index.trace);
                assertNull(graph.getToolTipText()); graph.close();
            });
            long warmStart = System.nanoTime();
            HistoryIndex warm = new HistoryIndex(new RecordingRepository().open(p));
            long warmNanos = System.nanoTime() - warmStart;
            assertEquals(190000, warm.all.size());
            assertEquals(140000, warm.get(150001).variables.get(0).value.getAsInt());
            System.out.printf("HISTORY_INDEX_PERF: coldViewerMs=%.1f warmRepositoryAndIndexMs=%.1f%n", loadedNanos / 1_000_000d, warmNanos / 1_000_000d);
            System.out.printf("HISTORY_PERF: events=200000 snapshots=190000 loadMs=%.1f inputMiB=%.1f heapUsedMiB=%.1f heapMaxMiB=%.1f%n",
                loadedNanos / 1_000_000d, (Files.size(p.resolve("calls.jsonl")) + Files.size(p.resolve("snapshots.jsonl"))) / 1048576d,
                java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576d,
                Runtime.getRuntime().maxMemory() / 1048576d);
        } finally { if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close); }
    }
    static void writeRecording(Path p) throws Exception {
        Files.writeString(p.resolve("recording.json"), "{\"schemaVersion\":2}");
        try (BufferedWriter calls = Files.newBufferedWriter(p.resolve("calls.jsonl"));
             BufferedWriter frames = Files.newBufferedWriter(p.resolve("snapshots.jsonl"))) {
            for (int c = 1; c <= 5000; c++) {
                calls.write("{\"kind\":\"CALL_START\",\"callId\":" + c + ",\"threadId\":1,\"className\":\"fixture.Service\",\"methodName\":\"load\"}\n");
                calls.write("{\"kind\":\"CALL_END\",\"callId\":" + c + "}\n");
            }
            for (int i = 0; i < 190000; i++) frames.write("{\"snapshotId\":" + (10001 + i) + ",\"callId\":" + (i % 5000 + 1)
                + ",\"line\":20,\"stack\":[" + (i % 5000 + 1) + "],\"variables\":[{\"name\":\"i\",\"value\":" + i + "}]}\n");
        }
    }

}
