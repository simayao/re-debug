package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.LongConsumer;

/** Bounded background pages; stale results cannot replace another invocation or variable. */
final class VariableTimelinePanel extends JPanel implements AutoCloseable {
    private final DefaultListModel<VariableTimeline.Change> rows = new DefaultListModel<>();
    private final JLabel status = ReDebugBundle.label("Select a variable to inspect its captured changes.");
    private final JButton next = ReDebugBundle.button("Next changes");
    private List<FrameSnapshot> frames = List.of();
    private String variable = "";
    private long callId, version;
    private int nextRow;
    private VariableTimeline.Value previous;
    private SwingWorker<VariableTimeline.Page, Void> worker;

    VariableTimelinePanel(LongConsumer navigate) {
        super(new BorderLayout(4, 4));
        JList<VariableTimeline.Change> changes = new JList<>(rows); changes.setFixedCellHeight(28);
        changes.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && changes.getSelectedValue() != null) navigate.accept(changes.getSelectedValue().snapshotId());
        });
        JPanel actions = ReDebugUi.row();
        JButton first = ReDebugBundle.button("First changes");
        first.addActionListener(event -> { nextRow = 0; previous = null; load(); });
        next.addActionListener(event -> load()); next.setEnabled(false);
        actions.add(first); actions.add(next);
        add(actions, BorderLayout.NORTH); add(ReDebugUi.scroll(changes), BorderLayout.CENTER); add(status, BorderLayout.SOUTH);
    }

    void open(HistorySession session, String variable) {
        cancel(); rows.clear(); this.variable = variable.trim(); this.callId = session.observedCallId();
        frames = session.index.call(callId); nextRow = 0; previous = null;
        load();
    }

    private void load() {
        cancel();
        if (variable.isEmpty() || frames.isEmpty()) {
            ReDebugBundle.text(status, "No captured frames or variable name for this invocation."); next.setEnabled(false); return;
        }
        long token = version; List<FrameSnapshot> source = frames; String name = variable;
        int start = nextRow; VariableTimeline.Value baseline = previous;
        ReDebugBundle.text(status, "Loading variable changes…"); next.setEnabled(false);
        worker = new SwingWorker<>() {
            @Override protected VariableTimeline.Page doInBackground() { return VariableTimeline.read(source, name, start, baseline, 500, 10000); }
            @Override protected void done() {
                if (isCancelled() || token != version) return;
                try {
                    VariableTimeline.Page page = get(); rows.clear(); rows.addAll(page.changes());
                    nextRow = page.nextRow(); previous = page.previous(); next.setEnabled(page.hasMore());
                    ReDebugBundle.text(status, "Call #%s · %s · scanned %s/%s frames · %s changes in this page", callId, name, nextRow, source.size(), rows.size());
                } catch (Exception failure) { ReDebugBundle.text(status, "Cannot load variable changes: %s", failure.getMessage()); }
            }
        };
        worker.execute();
    }

    void cancel() { version++; if (worker != null) { worker.cancel(true); worker = null; } }
    void reset() { cancel(); frames = List.of(); variable = ""; rows.clear(); next.setEnabled(false); }
    @Override public void close() { reset(); }
}
