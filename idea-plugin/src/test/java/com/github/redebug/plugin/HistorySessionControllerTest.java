package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import javax.swing.SwingUtilities;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class HistorySessionControllerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void navigationRejectsLateTransformationEvenWhenWorkerIgnoresInterruption() throws Exception {
        HistorySessionController controller = new HistorySessionController(history());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        AtomicInteger changes = new AtomicInteger(), failures = new AtomicInteger();
        controller.onChange(view -> changes.incrementAndGet());
        try {
            SwingUtilities.invokeAndWait(() -> controller.transform(draft -> {
                entered.countDown();
                boolean waiting = true;
                while (waiting) {
                    try { release.await(); waiting = false; }
                    catch (InterruptedException ignored) { /* Deliberately emulate an uncooperative reader. */ }
                }
                draft.first(); finished.countDown();
            }, error -> failures.incrementAndGet()));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> controller.update(HistorySession::last));
            release.countDown(); assertTrue(finished.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(5, controller.copy().cursor().snapshotId);
                assertEquals(1, changes.get()); assertEquals(0, failures.get());
            });
        } finally { release.countDown(); controller.close(); }
    }

    @Test public void currentTransformationPublishesAndClosedControllerCannotBeRevived() throws Exception {
        HistorySessionController controller = new HistorySessionController(history());
        CountDownLatch published = new CountDownLatch(1);
        controller.onChange(view -> published.countDown());
        try {
            SwingUtilities.invokeAndWait(() -> controller.transform(HistorySession::last, error -> fail(error.toString())));
            assertTrue(published.await(5, TimeUnit.SECONDS));
            assertEquals(5, controller.copy().cursor().snapshotId);
            HistorySession replacement = controller.copy(); long revision = controller.revision();
            controller.close();
            assertFalse(controller.replace(revision, replacement));
            assertFalse(controller.update(HistorySession::first)); assertNull(controller.copy());
        } finally { controller.close(); }
    }

    private HistorySession history() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Files.writeString(directory.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.writeString(directory.resolve("calls.jsonl"), "{\"kind\":\"CALL_START\",\"callId\":1,\"threadId\":1}\n");
        Files.writeString(directory.resolve("snapshots.jsonl"), "{\"snapshotId\":2,\"callId\":1,\"stack\":[1]}\n"
            + "{\"snapshotId\":5,\"callId\":1,\"stack\":[1]}\n");
        return HistorySession.load(directory);
    }
}
