package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import javax.swing.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class HistoryPanelLifecycleTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void cancellationAndReplacementCannotPublishOldResults() throws Exception {
        Path old = recording(2), current = recording(20);
        HistoryDebugPanel[] panel = new HistoryDebugPanel[1];
        AtomicInteger staleCallbacks = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(1);
        try {
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new HistoryDebugPanel(new HistoryDebugPanel.SourceNavigation() {
                    public String navigate(CallNode call, int line) { return "test"; }
                    public void clear() {}
                }, ignored -> {});
                panel[0].open(old, trace -> staleCallbacks.incrementAndGet());
                panel[0].cancelLoading();
                panel[0].open(current, trace -> ready.countDown());
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(20, panel[0].session().cursor().snapshotId);
                assertEquals(0, staleCallbacks.get());
                panel[0].open(old, trace -> staleCallbacks.incrementAndGet());
                panel[0].close();
            });
            SwingUtilities.invokeAndWait(() -> { assertNull(panel[0].session()); assertEquals(0, staleCallbacks.get()); });
        } finally { if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close); }
    }
    private Path recording(long snapshotId) throws Exception {
        Path directory = temporary.newFolder().toPath();
        Files.writeString(directory.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.writeString(directory.resolve("calls.jsonl"), "{\"kind\":\"CALL_START\",\"callId\":1,\"threadId\":1}");
        Files.writeString(directory.resolve("snapshots.jsonl"), "{\"snapshotId\":" + snapshotId + ",\"callId\":1,\"stack\":[1]}");
        return directory;
    }
}
