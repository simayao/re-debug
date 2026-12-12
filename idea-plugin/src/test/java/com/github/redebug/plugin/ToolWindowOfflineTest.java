package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.sun.net.httpserver.HttpServer;
import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises the real tool-window actions inside the IntelliJ test sandbox. */
public class ToolWindowOfflineTest extends BasePlatformTestCase {
    public void testRefreshOpenButtonsAndShortcutsNeverContactOnlineEndpoints() throws Exception {
        AtomicInteger onlineCalls = new AtomicInteger();
        HttpServer online = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        online.createContext("/", exchange -> { onlineCalls.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close(); });
        online.start();
        Path root = Files.createTempDirectory("history-tool-window");
        ReDebugToolWindowFactory.ReDebugPanel panel = null;
        try {
            Path recording = Files.createDirectories(root.resolve("one"));
            Files.writeString(recording.resolve("metadata.properties"), "request.method=POST\nrequest.url=http://127.0.0.1:"
                + online.getAddress().getPort() + "/business\n");
            Files.writeString(recording.resolve("recording.json"),
                "{\"schemaVersion\":2,\"response\":{\"status\":-1,\"dispatchStatus\":200}}");
            Files.writeString(recording.resolve("calls.jsonl"), "{\"kind\":\"CALL_START\",\"callId\":1,\"threadId\":1,\"className\":\"missing.Type\"}\n");
            Files.writeString(recording.resolve("snapshots.jsonl"), "{\"snapshotId\":2,\"callId\":1,\"line\":10,\"stack\":[1]}\n"
                + "{\"snapshotId\":5,\"callId\":1,\"line\":11,\"stack\":[1]}\n");
            RecorderSettings.Data data = RecorderSettings.getInstance(getProject()).data();
            data.outputDirectory = root.toString(); data.controlPort = online.getAddress().getPort();
            panel = new ReDebugToolWindowFactory.ReDebugPanel(getProject());
            panel.refresh();
            awaitLoaded(panel);
            assertEquals(2, panel.history().session().cursor().snapshotId);
            assertTrue(textAreaContains(panel.component(), "Final status unavailable · observed 200 at servlet dispatch exit"));
            JButton refresh = button(panel.component(), "Refresh local recordings");
            assertNotNull(refresh);
            HistorySession beforeRefresh = panel.history().session();
            refresh.doClick();
            for (int i = 0; i < 30; i++) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(10); }
            assertSame(beforeRefresh, panel.history().session());
            panel.history().jump(5);
            HistorySession beforeSearch = panel.history().session();
            field(panel.component(), "Search recordings").setText("post");
            for (int i = 0; i < 30; i++) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(10); }
            assertSame(beforeSearch, panel.history().session());
            assertEquals(5, panel.history().session().cursor().snapshotId);
            for (String name : new String[]{"Record next request", "Stop recording", "Check Agent", "Resend HTTP request", "Record + resend HTTP request"}) {
                JButton hiddenOnlineButton = button(panel.component(), name);
                assertNotNull(hiddenOnlineButton);
                hiddenOnlineButton.doClick(); // Must be guarded even when invoked while its tab is hidden.
            }
            for (String name : new String[]{"first", "last", "previous", "next", "back"}) {
                panel.history().getActionMap().get(name).actionPerformed(new ActionEvent(panel.history(), 0, name));
            }
            panel.history().jump(5); panel.history().observe(1);
            assertEquals(5, panel.history().session().cursor().snapshotId);
            assertEquals(0, onlineCalls.get());
            JTextField search = field(panel.component(), "Search recordings");
            assertNotNull(search);
            search.setText("no-such-recording");
            long searchDeadline = System.nanoTime() + 5_000_000_000L;
            while (panel.history().session() != null && System.nanoTime() < searchDeadline) {
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(10);
            }
            assertNull(panel.history().session());
            assertFalse(button(panel.component(), "Open in IDEA Debugger").isEnabled());
            search.setText("post"); awaitLoaded(panel);
            assertEquals(2, panel.history().session().cursor().snapshotId);
            assertEquals(0, onlineCalls.get());
            Path newRecording = Files.createDirectories(root.resolve("two"));
            for (String file : new String[]{"metadata.properties", "recording.json", "calls.jsonl"})
                Files.copy(recording.resolve(file), newRecording.resolve(file));
            Files.writeString(newRecording.resolve("snapshots.jsonl"), "{\"snapshotId\":7,\"callId\":1,\"line\":12,\"stack\":[1]}\n");
            Path broken = Files.createDirectories(root.resolve("broken"));
            Files.writeString(broken.resolve("recording.json"), "invalid manifest");
            HistorySession beforeNew = panel.history().session();
            button(panel.component(), "View new recordings").doClick();
            awaitLoaded(panel, beforeNew);
            assertEquals(7, panel.history().session().cursor().snapshotId);
            assertEquals("", search.getText());
            assertTrue(button(panel.component(), "Unreadable recordings: 1").isVisible());
            assertEquals(0, onlineCalls.get());
            panel.component().setSize(480, 820);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            for (int pass = 0; pass < 4; pass++) layout(panel.component());
            assertTrue(button(panel.component(), "Back to recordings").isVisible());
            findDisclosure(panel.history()).doClick();
            for (int pass = 0; pass < 4; pass++) layout(panel.component());
            assertFullyInsideRow(button(panel.component(), "Clear filters"));
            assertFullyInsideRow(button(panel.component(), "Cancel loading"));
            assertFullyInsideRow(button(panel.component(), "Back"));
            panel.component().setSize(1450, 1000);
            layout(panel.component());
            java.awt.image.BufferedImage preview = new java.awt.image.BufferedImage(1450, 1000, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = preview.createGraphics();
            panel.component().printAll(graphics); graphics.dispose();
            Path previewPath = Path.of("build/reports/history-ui.png");
            Files.createDirectories(previewPath.getParent()); javax.imageio.ImageIO.write(preview, "png", previewPath.toFile());
            // Version/cancellation handling: stale callbacks may not revive a disposed panel.
            panel.refresh(); panel.close(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertNull(panel.history().session()); assertEquals(0, onlineCalls.get());
        } finally {
            if (panel != null) panel.close();
            online.stop(0);
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
    public void testRelatedServiceOpensItsFailureSnapshot() throws Exception {
        Path root = Files.createTempDirectory("related-failure");
        var settings = RecorderSettings.getInstance(getProject()).data();
        String previous = settings.outputDirectory;
        settings.outputDirectory = root.toString();
        try {
            Files.createDirectories(root.resolve("z-upstream"));
            Files.createDirectories(root.resolve("a-downstream"));
            Files.writeString(root.resolve("z-upstream/recording.json"),
                "{\"schemaVersion\":2,\"httpTrace\":{\"traceId\":\"trace\",\"spanId\":\"up\"}}");
            Files.writeString(root.resolve("a-downstream/recording.json"),
                "{\"schemaVersion\":2,\"httpTrace\":{\"traceId\":\"trace\",\"spanId\":\"down\",\"parentSpanId\":\"up\"}}");
            Files.writeString(root.resolve("a-downstream/calls.jsonl"),
                "{\"kind\":\"CALL_START\",\"callId\":1,\"threadId\":1,\"className\":\"example.Downstream\"}\n"
                    + "{\"kind\":\"CALL_THROW\",\"callId\":1,\"sequence\":6}\n");
            Files.writeString(root.resolve("a-downstream/snapshots.jsonl"),
                "{\"snapshotId\":2,\"callId\":1,\"line\":10,\"stack\":[1]}\n"
                    + "{\"snapshotId\":5,\"callId\":1,\"line\":11,\"stack\":[1]}\n");
            try (var panel = new ReDebugToolWindowFactory.ReDebugPanel(getProject())) {
                panel.refresh();
                awaitLoaded(panel);
                var downstream = (JMenuItem) panel.traceMenu().getComponent(0);
                assertTrue(downstream.getText().startsWith("Downstream"));
                downstream.doClick();
                awaitCondition(() -> panel.history().session() != null && panel.history().session().cursor() != null
                    && panel.history().session().cursor().snapshotId == 5);
                panel.history().jump(2);
                var fallback = java.util.Arrays.stream(panel.traceMenu().getComponents())
                    .filter(JMenuItem.class::isInstance).map(JMenuItem.class::cast)
                    .filter(item -> item.getText().equals(ReDebugBundle.message("recording.traceLastLocalSnapshot")))
                    .findFirst().orElseThrow();
                fallback.doClick();
                assertEquals(5, panel.history().session().cursor().snapshotId);
            }
        } finally {
            settings.outputDirectory = previous;
            com.intellij.openapi.util.io.FileUtil.delete(root.toFile());
        }
    }

    public void testSettingsFeedbackDoesNotPersistDraftAndClearsAfterSaving() throws Exception {
        ReDebugToolWindowFactory.ReDebugPanel panel = new ReDebugToolWindowFactory.ReDebugPanel(getProject());
        try {
            RecorderSettings.Data settings = RecorderSettings.getInstance(getProject()).data();
            int originalPort = settings.controlPort;
            JTextField port = field(panel.component(), "Control port");
            assertNotNull(port);
            port.setText("70000");
            awaitCondition(() -> "error".equals(port.getClientProperty("JComponent.outline")));
            assertEquals(originalPort, settings.controlPort);
            port.setText("63344");
            awaitCondition(() -> labelWithText(panel.component(), "Unsaved settings changes"));
            assertEquals(originalPort, settings.controlPort);
            button(panel.component(), "Save settings").doClick();
            assertEquals(63344, settings.controlPort);
            assertTrue(labelWithText(panel.component(), "No unsaved settings changes"));
            assertNull(port.getClientProperty("JComponent.outline"));
        } finally { panel.close(); }
    }
    private static void awaitCondition(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("UI condition did not become true");
    }
    private static boolean textAreaContains(Container parent, String text) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JTextArea area && area.getText().contains(text)) return true;
            if (child instanceof Container nested && textAreaContains(nested, text)) return true;
        }
        return false;
    }

    private static boolean labelWithText(Container parent, String text) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JLabel label && text.equals(label.getText())) return true;
            if (child instanceof Container nested && labelWithText(nested, text)) return true;
        }
        return false;
    }
    private static void awaitLoaded(ReDebugToolWindowFactory.ReDebugPanel panel) throws Exception { awaitLoaded(panel, null); }
    private static void awaitLoaded(ReDebugToolWindowFactory.ReDebugPanel panel, HistorySession previous) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        do {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (panel.history().session() != null && panel.history().session() != previous) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("local history did not load");
    }
    private static void assertFullyInsideRow(JButton button) {
        assertNotNull(button);
        assertTrue(button.getText() + " clipped horizontally", button.getX() >= 0
            && button.getX() + button.getWidth() <= button.getParent().getWidth());
        assertTrue(button.getText() + " clipped vertically", button.getY() >= 0
            && button.getY() + button.getHeight() <= button.getParent().getHeight());
    }
    private static void layout(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents()) if (child instanceof Container container) layout(container);
    }
    private static javax.swing.AbstractButton findDisclosure(Container parent) {
        for (Component child : parent.getComponents()) {
            if (child instanceof javax.swing.AbstractButton button
                && button.getText().contains("Filters and debug navigation")) return button;
            if (child instanceof Container container) {
                var found = findDisclosure(container);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static JButton button(Container parent, String text) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JButton b && (text.equals(b.getText()) || text.equals(b.getAccessibleContext().getAccessibleName()))) return b;
            if (child instanceof Container c) { JButton found = button(c, text); if (found != null) return found; }
        }
        return null;
    }
    private static JTextField field(Container parent, String accessibleName) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JTextField field && accessibleName.equals(field.getAccessibleContext().getAccessibleName())) return field;
            if (child instanceof Container container) { JTextField field = field(container, accessibleName); if (field != null) return field; }
        }
        return null;
    }
}
