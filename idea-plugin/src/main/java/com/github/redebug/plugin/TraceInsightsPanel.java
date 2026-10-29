package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

final class TraceInsightsPanel extends JPanel implements AutoCloseable {
    private final DefaultListModel<CallNode> slow = new DefaultListModel<>(), failed = new DefaultListModel<>();
    private final JTextArea comparison = new JTextArea();
    private long version;
    private RequestTrace trace;

    TraceInsightsPanel(Consumer<CallNode> select) {
        super(new BorderLayout());
        JTabbedPane tabs = new JTabbedPane();
        ReDebugBundle.tab(tabs, "Slowest calls", list(slow, select));
        ReDebugBundle.tab(tabs, "Exception paths", list(failed, select));
        ReDebugUi.readOnly(comparison); comparison.setLineWrap(true); comparison.setWrapStyleWord(true);
        ReDebugBundle.tab(tabs, "Compare recordings", ReDebugUi.scroll(comparison));
        add(ReDebugUi.hint("Top 100 calls. Times include children and may overlap across threads."), BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);
    }

    private JScrollPane list(DefaultListModel<CallNode> model, Consumer<CallNode> select) {
        JList<CallNode> list = new JList<>(model);
        list.setFixedCellHeight(30);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focus) {
                CallNode call = (CallNode) value;
                JLabel label = (JLabel) super.getListCellRendererComponent(owner, String.format(java.util.Locale.ROOT,
                    "%.3f ms · %s · %s", call.durationNanos / 1_000_000d, call.label(), call.failureMessage), index, selected, focus);
                label.setToolTipText(trace == null ? "" : RecordingAnalysis.path(trace, call));
                return label;
            }
        });
        list.addListSelectionListener(event -> { if (!event.getValueIsAdjusting() && list.getSelectedValue() != null) select.accept(list.getSelectedValue()); });
        return ReDebugUi.scroll(list);
    }

    void setTrace(RequestTrace trace) {
        this.trace = trace;
        long token = ++version;
        slow.clear(); failed.clear();
        if (trace == null) return;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> List.of(RecordingAnalysis.slowest(trace), RecordingAnalysis.failures(trace)))
            .thenAccept(result -> SwingUtilities.invokeLater(() -> {
                if (version != token) return;
                slow.addAll(result.get(0)); failed.addAll(result.get(1));
            }));
    }
    void comparison(String text) { ReDebugBundle.raw(comparison, text); comparison.setCaretPosition(0); }
    @Override public void close() { version++; trace = null; slow.clear(); failed.clear(); }
}
