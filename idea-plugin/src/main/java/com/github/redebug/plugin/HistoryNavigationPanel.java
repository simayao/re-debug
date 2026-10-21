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
    private final JTextField variable = new JTextField(12);
    private final JTextArea differences = new JTextArea(3, 60);
    private SwingWorker<String, Void> differenceTask;
    HistoryNavigationPanel(HistoryDebugProcess process) {
        super(new BorderLayout(4, 4)); this.process = process;
        setBorder(BorderFactory.createEmptyBorder(6, 6, 4, 6));
        ReDebugUi.scope(scope);
        JPanel header = ReDebugUi.stack();
        JLabel mode = ReDebugUi.hint("Read-only history · Recorded data");
        mode.setBorder(BorderFactory.createEmptyBorder(0, 6, 4, 6)); header.add(mode);
        JPanel actions = ReDebugUi.row();
        button(actions, "First", () -> process.navigate(HistorySession::first));
        button(actions, "Previous", () -> process.navigate(history -> history.move(-1)));
        button(actions, "Next", () -> process.navigate(history -> history.move(1)));
        button(actions, "Last", () -> process.navigate(HistorySession::last));
        button(actions, "Back", () -> process.navigate(HistorySession::back));
        actions.add(scope);
        header.add(actions);
        JPanel jump = ReDebugUi.row();
        jump.add(ReDebugUi.label("Snapshot ID", id)); jump.add(id);
        button(jump, "Jump", this::jump);
        header.add(jump);
        JPanel search = ReDebugUi.row();
        search.add(ReDebugUi.label("Class / method", filter)); search.add(filter);
        search.add(ReDebugUi.label("Line", line)); search.add(line);
        button(search, "Filter", this::filter);
        button(search, "Cancel filtering", process::cancelFiltering);
        JPanel debugging = ReDebugUi.row();
        button(debugging, "Step over", () -> process.transform(HistorySession::stepOver));
        button(debugging, "Step out", () -> process.transform(HistorySession::stepOut));
        button(debugging, "Next exception", () -> process.transform(HistorySession::nextException));
        debugging.add(ReDebugUi.label("Variable", variable)); debugging.add(variable);
        button(debugging, "Next change", () -> { String name = variable.getText(); process.transform(history -> history.nextChange(name)); });
        JPanel extra = ReDebugUi.stack();
        extra.add(search); extra.add(debugging);
        JScrollPane extraScroll = ReDebugUi.scroll(extra);
        extraScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        extraScroll.setPreferredSize(new java.awt.Dimension(300, 112));
        jump.add(ReDebugUi.disclosure("Filters and debug navigation", extraScroll, header));
        header.add(extraScroll);
        position.setBorder(BorderFactory.createEmptyBorder(3, 6, 5, 6));
        position.addPropertyChangeListener("text", event -> position.setToolTipText(position.getText()));
        header.add(position); add(header, BorderLayout.NORTH);
        ReDebugUi.readOnly(differences); differences.setLineWrap(true); differences.setWrapStyleWord(true);
        JTabbedPane content = new JTabbedPane();
        content.addTab("Snapshots", ReDebugUi.scroll(snapshots));
        content.addTab("Changes", ReDebugUi.scroll(differences));
        add(content, BorderLayout.CENTER);
        snapshots.setFixedCellHeight(26); snapshots.setFixedCellWidth(800);
        snapshots.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        snapshots.setCellRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int row, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, row, selected, focus);
                FrameSnapshot frame = (FrameSnapshot) value;
                label.setText("#" + frame.snapshotId + " · call #" + frame.callId + " · " + frame + " · +" + frame.offsetNanos + " ns");
                return label;
            }
        });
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
        if (differenceTask != null) { differenceTask.cancel(true); differenceTask = null; }
        if (view == null) { position.setText("History session stopped"); differences.setText(""); snapshots.setModel(new DefaultListModel<>()); displayed = List.of(); return; }
        HistorySession history = process.controller().copy();
        if (history == null) return;
        updating = true;
        try {
            differences.setText("Loading captured differences…");
            differenceTask = new SwingWorker<>() {
                @Override protected String doInBackground() { return history.differences(); }
                @Override protected void done() {
                    if (isCancelled() || !process.controller().isCurrent(view.version())) return;
                    try { differences.setText(get()); differences.setCaretPosition(0); }
                    catch (Exception failure) { differences.setText("Captured differences unavailable"); }
                }
            };
            differenceTask.execute();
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
