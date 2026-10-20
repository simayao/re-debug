package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.BorderLayout;
import java.util.List;

/** Navigation and diagnostics only; Frames and Variables are supplied by the native debugger. */
final class HistoryNavigationPanel extends JPanel {
    private final HistoryDebugProcess process;
    private final JLabel position = new JLabel();
    private final JTextField id = new JTextField(8), filter = new JTextField(16), line = new JTextField(4);
    private final JComboBox<HistorySession.Scope> scope = new JComboBox<>(HistorySession.Scope.values());
    private final JList<FrameSnapshot> snapshots = new JList<>();
    private List<FrameSnapshot> displayed = List.of();
    private boolean updating;
    HistoryNavigationPanel(HistoryDebugProcess process) {
        super(new BorderLayout(4, 4)); this.process = process;
        JPanel header = new JPanel(); header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.add(new JLabel("ReDebug History · Read-only · recorded data · current source version unverified"));
        JPanel actions = new JPanel(new WrappingFlowLayout());
        button(actions, "First", () -> process.navigate(HistorySession::first));
        button(actions, "Previous", () -> process.navigate(history -> history.move(-1)));
        button(actions, "Next", () -> process.navigate(history -> history.move(1)));
        button(actions, "Last", () -> process.navigate(HistorySession::last));
        button(actions, "Back", () -> process.navigate(HistorySession::back));
        actions.add(scope); actions.add(new JLabel("Snapshot ID")); actions.add(id);
        button(actions, "Jump", this::jump);
        header.add(actions);
        JPanel search = new JPanel(new WrappingFlowLayout());
        search.add(new JLabel("Class / method")); search.add(filter);
        search.add(new JLabel("Line")); search.add(line);
        button(search, "Filter", this::filter);
        button(search, "Cancel filtering", process::cancelFiltering);
        header.add(search); header.add(position); add(header, BorderLayout.NORTH);
        snapshots.setFixedCellHeight(24); snapshots.setFixedCellWidth(800);
        snapshots.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        snapshots.setCellRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int row, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, row, selected, focus);
                FrameSnapshot frame = (FrameSnapshot) value;
                label.setText("#" + frame.snapshotId + " · call #" + frame.callId + " · " + frame + " · +" + frame.offsetNanos + " ns");
                return label;
            }
        });
        add(new JScrollPane(snapshots), BorderLayout.CENTER);
        snapshots.addListSelectionListener(event -> {
            if (!updating && !event.getValueIsAdjusting() && snapshots.getSelectedValue() != null) process.jump(snapshots.getSelectedValue().snapshotId);
        });
        scope.addActionListener(event -> {
            HistorySession.Scope selected = (HistorySession.Scope) scope.getSelectedItem();
            if (!updating) process.transform(history -> history.setScope(selected));
        });
        id.addActionListener(event -> jump()); filter.addActionListener(event -> filter()); line.addActionListener(event -> filter());
        refresh(process.controller().view());
    }
    void refresh(HistoryView view) {
        if (view == null) { position.setText("History session stopped"); snapshots.setModel(new DefaultListModel<>()); displayed = List.of(); return; }
        HistorySession history = process.controller().copy();
        if (history == null) return;
        updating = true;
        try {
            scope.setSelectedItem(history.scope());
            filter.setText(history.filterText()); line.setText(history.sourceLine() < 0 ? "" : Integer.toString(history.sourceLine()));
            if (displayed != history.visible()) {
                displayed = history.visible();
                List<FrameSnapshot> rows = displayed;
                snapshots.setModel(new AbstractListModel<>() {
                    @Override public int getSize() { return rows.size(); }
                    @Override public FrameSnapshot getElementAt(int index) { return rows.get(index); }
                });
            }
            int row = view.cursor() == null ? -1 : java.util.Collections.binarySearch(displayed, view.cursor(),
                java.util.Comparator.comparingLong(frame -> frame.snapshotId));
            snapshots.setSelectedIndex(row >= 0 ? row : -1);
            if (row >= 0) snapshots.ensureIndexIsVisible(row);
            position.setText("Cursor #" + (view.cursor() == null ? "none" : view.cursor().snapshotId)
                + " · observing call #" + history.observedCallId() + " · " + displayed.size() + " visible snapshots"
                + (row < 0 && view.cursor() != null ? " · cursor outside filter" : "")
                + (view.diagnostics().isEmpty() ? "" : " · recording diagnostics available in Variables metadata"));
        } finally { updating = false; }
    }
    private void jump() {
        try { if (!process.jump(Long.parseLong(id.getText().trim()))) position.setText("Snapshot was not captured; position unchanged"); }
        catch (NumberFormatException invalid) { position.setText("Enter a numeric snapshot ID"); }
    }
    private void filter() {
        try {
            int number = line.getText().isBlank() ? -1 : Integer.parseInt(line.getText().trim());
            if (number != -1 && number < 1) throw new NumberFormatException();
            String text = filter.getText();
            process.transform(history -> history.filter(text, number));
            position.setText("Filtering local snapshots…");
        } catch (NumberFormatException invalid) { position.setText("Enter a positive source line or leave it empty"); }
    }
    private static void button(JPanel panel, String label, Runnable action) {
        JButton button = new JButton(label); button.addActionListener(event -> action.run()); panel.add(button);
    }
}
