package com.github.redebug.plugin;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class ExceptionFramePresentationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void onlyLastCapturedStateBeforeThrowIsAnExceptionFrame() {
        CallNode call = HistorySessionTest.call(1, 0, 1);
        call.failed = true; call.endSequence = 9;
        FrameSnapshot before = HistorySessionTest.frame(2, 1, 10, 1L);
        FrameSnapshot last = HistorySessionTest.frame(6, 1, 20, 1L);
        FrameSnapshot damagedFuture = HistorySessionTest.frame(12, 1, 30, 1L);
        HistoryIndex index = new HistoryIndex(new RequestTrace(null, 2, Map.of(1L, call),
            Map.of(1L, List.of(before, last, damagedFuture))));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, before));
        assertTrue(ExceptionFramePresentation.isExceptionFrame(index, last));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, damagedFuture));
        call.failed = false;
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, last));
        call.failed = true; call.endSequence = 0;
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, last));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, null));
    }

    @Test public void missingCallAndUnavailableMetadataAreNotMislabelled() {
        FrameSnapshot unavailable = new FrameSnapshot(2, 1, 10, 0, List.of(1L), List.of(), null, false);
        CallNode call = HistorySessionTest.call(1, 0, 1); call.failed = true; call.endSequence = 3;
        HistoryIndex index = new HistoryIndex(new RequestTrace(null, 2, Map.of(1L, call), Map.of(1L, List.of(unavailable))));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, unavailable));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, HistorySessionTest.frame(4, 99, 1)));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(null, unavailable));
        assertFalse(ExceptionFramePresentation.details(call).isBlank());
    }

    @Test public void legacyFailureWithoutEventSequenceStillMarksItsLastCapturedFrame() {
        CallNode call = HistorySessionTest.call(1, 0, 1); call.failed = true;
        FrameSnapshot first = HistorySessionTest.frame(2, 1, 10, 1L), last = HistorySessionTest.frame(6, 1, 20, 1L);
        HistoryIndex index = new HistoryIndex(new RequestTrace(null, 1, Map.of(1L, call), Map.of(1L, List.of(first, last))));
        assertFalse(ExceptionFramePresentation.isExceptionFrame(index, first));
        assertTrue(ExceptionFramePresentation.isExceptionFrame(index, last));
    }

    @Test public void selectedRowsKeepSelectionContrastAndRendererReuseClearsErrorStyles() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            CallNode call = HistorySessionTest.call(1, 0, 1); call.failed = true; call.failureMessage = "IllegalStateException: example";
            DefaultListCellRenderer renderer = new DefaultListCellRenderer();
            JList<String> list = new JList<>();
            list.setSelectionBackground(Color.BLUE); list.setSelectionForeground(Color.WHITE);
            JLabel label = (JLabel) renderer.getListCellRendererComponent(list, "exception", 0, true, false);
            ExceptionFramePresentation.decorate(label, true, true, call);
            assertNotNull(label.getIcon()); assertTrue(label.getFont().isBold());
            assertEquals(Color.WHITE, label.getForeground()); assertEquals(Color.BLUE, label.getBackground());
            assertTrue(label.getToolTipText().contains("IllegalStateException: example"));
            label = (JLabel) renderer.getListCellRendererComponent(list, "normal", 1, false, false);
            ExceptionFramePresentation.decorate(label, false, false, null);
            assertNull(label.getIcon()); assertNull(label.getToolTipText()); assertFalse(label.getFont().isBold());
            assertEquals(list.getBackground(), label.getBackground());
        });
    }

    @Test public void historyPanelShowsTimelineAndStackBadgesAndClearsBannerOnReset() throws Exception {
        Path dir = temporary.newFolder().toPath();
        Files.writeString(dir.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.writeString(dir.resolve("calls.jsonl"), """
            {"kind":"CALL_START","callId":1,"className":"example.Service","methodName":"load","threadId":1}
            {"kind":"CALL_THROW","callId":1,"sequence":9,"failureMessage":"java.lang.IllegalStateException: example failure"}
            """);
        Files.writeString(dir.resolve("snapshots.jsonl"), """
            {"snapshotId":2,"callId":1,"line":10,"stack":[1]}
            {"snapshotId":6,"callId":1,"line":20,"stack":[1]}
            """);
        CountDownLatch loaded = new CountDownLatch(1); HistoryDebugPanel[] panel = new HistoryDebugPanel[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new HistoryDebugPanel(new HistoryDebugPanel.SourceNavigation() {
                    public String navigate(CallNode call, int line) { return "test"; }
                    public void clear() {}
                }, ignored -> {});
                panel[0].open(dir, ignored -> loaded.countDown());
            });
            assertTrue(loaded.await(10, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertTrue(ExceptionFramePresentation.isExceptionFrame(panel[0].session().index, panel[0].session().index.get(6)));
                java.util.List<JList<?>> lists = new java.util.ArrayList<>(); collectLists(panel[0], lists);
                int timelines = 0, stacks = 0;
                for (JList<?> list : lists) {
                    if (list.getModel().getSize() == 0) continue;
                    Object first = list.getModel().getElementAt(0);
                    if (first instanceof FrameSnapshot) {
                        timelines++;
                        assertNull(render(list, 0).getIcon());
                        JLabel last = render(list, 1);
                        assertNotNull(last.getIcon()); assertTrue(last.getFont().isBold());
                        assertTrue(last.getText().contains(ReDebugBundle.message("Exception exit · last captured state")));
                    } else if (first instanceof HistoryIndex.StackLayer) {
                        stacks++; assertNotNull(render(list, 0).getIcon());
                        assertTrue(render(list, 0).getText().contains(ReDebugBundle.message("Exception exit")));
                    }
                }
                assertEquals(1, timelines); assertEquals(1, stacks);
                assertTrue(hasVisibleErrorBanner(panel[0]));
                panel[0].setSize(450, 360); layout(panel[0]);
                for (JList<?> list : lists) {
                    if (list.getModel().getSize() == 0) continue;
                    Object first = list.getModel().getElementAt(0);
                    if (first instanceof FrameSnapshot || first instanceof HistoryIndex.StackLayer) {
                        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, list);
                        assertTrue("Compact view must leave room for a row: " + first.getClass().getSimpleName(),
                            viewport.getExtentSize().height >= list.getFontMetrics(list.getFont()).getHeight());
                    }
                }
                panel[0].setSize(1100, 850); layout(panel[0]);
                BufferedImage image = new BufferedImage(1100, 850, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = image.createGraphics(); panel[0].paint(graphics); graphics.dispose();
                try {
                    Path target = Path.of("build/reports/exception-frames-ui.png"); Files.createDirectories(target.getParent());
                    javax.imageio.ImageIO.write(image, "png", target.toFile());
                } catch (java.io.IOException failure) { throw new AssertionError(failure); }
                panel[0].reset(); assertFalse(hasVisibleErrorBanner(panel[0]));
            });
        } finally { if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close); }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static JLabel render(JList list, int row) {
        return (JLabel) list.getCellRenderer().getListCellRendererComponent(list, list.getModel().getElementAt(row), row, false, false);
    }
    private static void collectLists(Container root, java.util.List<JList<?>> result) {
        for (Component component : root.getComponents()) {
            if (component instanceof JList<?> list) result.add(list);
            if (component instanceof Container child) collectLists(child, result);
        }
    }
    private static boolean hasVisibleErrorBanner(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JLabel label && label.isVisible() && label.getText() != null
                && label.getText().contains("example failure")) return true;
            if (component instanceof Container child && hasVisibleErrorBanner(child)) return true;
        }
        return false;
    }
    private static void layout(Container root) {
        root.doLayout(); for (Component component : root.getComponents()) if (component instanceof Container child) layout(child);
    }
}
