package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import com.google.gson.*;
import javax.swing.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class RecordingOptimizationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path recording(int value) throws Exception {
        Path directory = temporary.newFolder().toPath();
        Files.writeString(directory.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.writeString(directory.resolve("calls.jsonl"), "{\"kind\":\"CALL_START\",\"callId\":1,\"className\":\"app.Order\",\"methodName\":\"run\",\"threadId\":1}\n"
            + "{\"kind\":\"CALL_THROW\",\"callId\":1,\"sequence\":9,\"durationNanos\":120000}\n");
        Files.writeString(directory.resolve("snapshots.jsonl"), "{\"snapshotId\":2,\"callId\":1,\"line\":10,\"stack\":[1],\"variables\":[{\"name\":\"value\",\"value\":" + value + "}]}\n");
        return directory;
    }

    @Test public void warmIndexPreservesFrozenValuesAndRebuildsAfterSameSizeSameTimestampSourceEdit() throws Exception {
        Path directory = recording(1);
        RequestTrace cold = new RecordingRepository().open(directory);
        assertTrue(Files.isRegularFile(directory.resolve(".snapshot-index-v1")));
        RequestTrace warm = new RecordingRepository().open(directory);
        assertEquals(cold.frames.get(1L).get(0).snapshotId, warm.frames.get(1L).get(0).snapshotId);
        assertEquals(1, warm.frames.get(1L).get(0).variables.get(0).value.getAsInt());
        Path source = directory.resolve("snapshots.jsonl"); var modified = Files.getLastModifiedTime(source);
        Files.writeString(source, Files.readString(source).replace("\"value\":1", "\"value\":2"));
        Files.setLastModifiedTime(source, modified);
        RequestTrace changed = new RecordingRepository().open(directory);
        assertEquals(2, changed.frames.get(1L).get(0).variables.get(0).value.getAsInt());
    }

    @Test public void corruptCacheFallsBackAndCorruptSourceStillReportsDiagnostics() throws Exception {
        Path directory = recording(1); new RecordingRepository().open(directory);
        Path index = directory.resolve(".snapshot-index-v1"); byte[] content = Files.readAllBytes(index);
        content[content.length - 1] ^= 1; Files.write(index, content);
        assertEquals(1, new RecordingRepository().open(directory).frames.size());
        Files.writeString(directory.resolve("snapshots.jsonl"), "not json\n");
        RequestTrace broken = new RecordingRepository().open(directory);
        assertTrue(broken.frames.isEmpty()); assertTrue(broken.diagnostics.toString().contains("corrupt row"));
    }

    @Test public void pinProtectsManualDeletionAndPreviewCountsBytesWithoutFollowingLinks() throws Exception {
        Path directory = recording(1);
        RecordingFiles.pin(List.of(directory), true);
        assertThrows(java.io.IOException.class, () -> RecordingFiles.preview(List.of(directory)));
        RecordingFiles.pin(List.of(directory), false);
        var preview = RecordingFiles.preview(List.of(directory));
        assertTrue(preview.bytes() > 0);
        RecordingFiles.pin(List.of(directory), true);
        assertThrows(java.io.IOException.class, () -> RecordingFiles.delete(preview));
        RecordingFiles.pin(List.of(directory), false); RecordingFiles.delete(preview);
        assertFalse(Files.exists(directory));
    }

    @Test public void comparisonShowsCapturedVariableChangesAndExceptionPaths() throws Exception {
        RequestTrace before = new RecordingRepository().open(recording(1)), after = new RecordingRepository().open(recording(2));
        String comparison = RecordingAnalysis.differences(before, after).get(0).details();
        assertTrue(comparison, comparison.contains("value: 1 → 2"));
        assertEquals(1, RecordingAnalysis.failures(before).size());
        assertEquals("Order.run", RecordingAnalysis.path(before, RecordingAnalysis.failures(before).get(0)));
    }

    @Test public void comparisonPrioritizesFailureBeyondPreviousLimitWithoutSnapshot() {
        Map<Long, CallNode> calls = new LinkedHashMap<>();
        for (long id = 1; id <= 201; id++) {
            calls.put(id, new CallNode(id, 0, "app.Service", "method" + id, "()V", "main"));
        }
        CallNode failure = calls.get(201L);
        failure.failed = true;
        RequestTrace before = new RequestTrace(null, 2, Map.of(), Map.of());
        RequestTrace after = new RequestTrace(null, 2, calls, Map.of());

        List<RecordingAnalysis.Difference> differences = RecordingAnalysis.differences(before, after);
        assertEquals(201, differences.size());
        assertSame(failure, differences.get(0).failure());
        assertEquals(1, differences.get(0).failureIncrease());
    }

    @Test public void diagnosticExportExcludesCredentialsRequestsAndRawErrors() {
        RecorderSettings.Data settings = new RecorderSettings.Data(); settings.token = "secret-token";
        JsonObject status = JsonParser.parseString("{\"state\":\"failed\",\"bufferedBytes\":123,\"lastError\":\"password=private\",\"lastRecording\":\"/private/path\",\"token\":\"secret-token\"}").getAsJsonObject();
        String report = DiagnosticsReport.create(settings, List.of(status));
        assertFalse(report.contains("secret-token")); assertFalse(report.contains("password")); assertFalse(report.contains("/private/path"));
        JsonObject service = JsonParser.parseString(report).getAsJsonObject().getAsJsonArray("services").get(0).getAsJsonObject();
        assertEquals(123, service.get("bufferedBytes").getAsInt()); assertTrue(service.get("hasError").getAsBoolean());
    }

    @Test public void resourceSettingsRoundTripThroughUiAndAgentOptions() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RecorderSettings.Data settings = new RecorderSettings.Data();
            assertEquals("skip", settings.admissionPolicy);
            settings.retentionCount = 100; settings.lineSnapshotInterval = 10; settings.excludeMethods = "*#toString";
            RecordingLimitsPanel panel = new RecordingLimitsPanel(); panel.load(settings);
            RecorderSettings.Data saved = new RecorderSettings.Data(); panel.apply(panel.values(), saved);
            String options = AgentInjectionSupport.resourceOptions(saved);
            assertTrue(options.contains("admissionPolicy=skip")); assertTrue(options.contains("retentionCount=100"));
            assertTrue(options.contains("lineSnapshotInterval=10")); assertEquals("*#toString", saved.excludeMethods);
        });
    }

    @Test public void graphDisplaysBeyondOldLimitAndPaintingOnlyNeedsViewport() throws Exception {
        Map<Long, CallNode> calls = new LinkedHashMap<>();
        for (long i = 1; i <= 5000; i++) calls.put(i, new CallNode(i, 0, "app.Service", "method", "()V", "main"));
        CallGraphCanvas[] graph = new CallGraphCanvas[1];
        try {
            SwingUtilities.invokeAndWait(() -> { graph[0] = new CallGraphCanvas(); graph[0].setTrace(new RequestTrace(null, 2, calls, Map.of())); });
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            int[] count = new int[1];
            do {
                SwingUtilities.invokeAndWait(() -> count[0] = graph[0].displayedCalls());
                if (count[0] == 5000) break;
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
            assertEquals(5000, count[0]);
            SwingUtilities.invokeAndWait(() -> {
                graph[0].setSize(900, 500); graph[0].select(4999);
                var image = new java.awt.image.BufferedImage(900, 500, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var graphics = image.createGraphics(); try { graph[0].paint(graphics); } finally { graphics.dispose(); }
            });
        } finally { if (graph[0] != null) SwingUtilities.invokeAndWait(graph[0]::close); }
    }

    @Test public void alignsCapturedValueChangesAndRejectsConcurrentCallOrder() throws Exception {
        var repository = new RecordingRepository();
        var baseline = repository.open(recording(1));
        var current = repository.open(recording(2));

        var change = RecordingAnalysis.firstChange(baseline, current);
        assertEquals("recording.variableChanged", change.message());
        assertEquals(Long.valueOf(2), change.snapshot());

        var calls = new LinkedHashMap<>(current.calls);
        calls.put(3L, new CallNode(3, 1, "app.Order", "async", "()V", "worker", 2, 3));
        var concurrent = new RequestTrace(current.directory, 2, calls, current.frames);
        assertEquals("recording.alignmentUnavailable", RecordingAnalysis.firstChange(baseline, concurrent).message());
    }
}
