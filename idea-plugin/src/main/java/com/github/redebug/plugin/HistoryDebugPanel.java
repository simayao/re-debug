package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** Offline browser. Its only external capability is navigating local source. */
final class HistoryDebugPanel extends JPanel implements AutoCloseable {
    interface SourceNavigation {
        String navigate(CallNode call, int line);
        default void navigate(CallNode call, int line, Consumer<String> result) { result.accept(navigate(call, line)); }
        void clear();
    }
    private final SourceNavigation source;
    private final Consumer<Long> selectedCall;
    private final JList<FrameSnapshot> frames = new JList<>();
    private final DefaultListModel<HistoryIndex.StackLayer> stackModel = new DefaultListModel<>();
    private final JList<HistoryIndex.StackLayer> stack = new JList<>(stackModel);
    private final JTree variables = new JTree(VariableTree.model(List.of()));
    private final JLabel banner = new JLabel("Read-only debug · Browsing recorded data · No request execution");
    private final JLabel position = new JLabel("Select a recording");
    private final JLabel provenance = new JLabel("Variables not captured");
    private final JLabel navigation = new JLabel("Source is resolved against the current checkout; version is unverified.");
    private final JTextArea diagnostics = new JTextArea(2, 50);
    private final JTextField jumpId = new JTextField(8);
    private final JTextField filter = new JTextField(16);
    private final JTextField line = new JTextField(5);
    private final JComboBox<HistorySession.Scope> scope = new JComboBox<>(HistorySession.Scope.values());
    private HistorySession session;
    private List<FrameSnapshot> displayed = List.of();
    private SwingWorker<?, ?> worker;
    private long version;
    private boolean updating;
    private boolean closed;

    HistoryDebugPanel(SourceNavigation source, Consumer<Long> selectedCall) {
        super(new BorderLayout(4, 4));
        this.source = source; this.selectedCall = selectedCall;
        JPanel heading = new JPanel();
        heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
        banner.setToolTipText(banner.getText());
        heading.add(banner);
        JPanel actions = new JPanel(new WrappingFlowLayout());
        button(actions, "First", this::first);
        button(actions, "Previous", () -> move(-1));
        button(actions, "Next", () -> move(1));
        button(actions, "Last", this::last);
        button(actions, "Back", this::back);
        actions.add(scope);
        heading.add(actions);
        JPanel jump = new JPanel(new WrappingFlowLayout());
        jump.add(new JLabel("Snapshot ID")); jump.add(jumpId);
        button(jump, "Jump", this::jumpFromField);
        button(jump, "Cancel loading", this::cancelLoading);
        heading.add(jump);
        JPanel search = new JPanel(new WrappingFlowLayout());
        search.add(new JLabel("Class / method")); search.add(filter);
        search.add(new JLabel("Line")); search.add(line);
        button(search, "Filter", this::applyFilter);
        heading.add(search);
        heading.add(position);
        add(heading, BorderLayout.NORTH);
        setMinimumSize(new Dimension(320, 300));
        frames.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        stack.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        frames.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                FrameSnapshot frame = (FrameSnapshot) value;
                CallNode call = session == null ? null : session.index.trace.calls.get(frame.callId);
                label.setText("#" + frame.snapshotId + " · +" + String.format("%.3f", frame.offsetNanos / 1_000_000d)
                    + " ms · " + (call == null ? "[missing call #" + frame.callId + "]" : call.threadLabel() + " · " + call.label())
                    + " · " + frame);
                return label;
            }
        });
        // Avoid measuring every row in a large recording on the event thread.
        frames.setFixedCellHeight(24); frames.setFixedCellWidth(700);
        variables.setRootVisible(false); variables.setShowsRootHandles(true);
        JPanel values = new JPanel(new BorderLayout());
        values.add(provenance, BorderLayout.NORTH);
        values.add(new JScrollPane(variables), BorderLayout.CENTER);
        JSplitPane lower = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(stack), values);
        lower.setResizeWeight(0.4);
        lower.getLeftComponent().setMinimumSize(new Dimension(90, 60));
        values.setMinimumSize(new Dimension(120, 60));
        lower.setPreferredSize(new Dimension(320, 200));
        JSplitPane body = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(frames), lower);
        body.setResizeWeight(0.5);
        body.getTopComponent().setPreferredSize(new Dimension(320, 130));
        body.getTopComponent().setMinimumSize(new Dimension(100, 70));
        add(body, BorderLayout.CENTER);
        JPanel foot = new JPanel(new BorderLayout());
        diagnostics.setEditable(false); diagnostics.setLineWrap(true); diagnostics.setWrapStyleWord(true);
        foot.add(new JScrollPane(diagnostics), BorderLayout.CENTER); foot.add(navigation, BorderLayout.SOUTH);
        add(foot, BorderLayout.SOUTH);
        frames.addListSelectionListener(event -> {
            if (!updating && !event.getValueIsAdjusting() && session != null && frames.getSelectedValue() != null) {
                cancelWork(); session.select(frames.getSelectedValue()); render();
            }
        });
        stack.addListSelectionListener(event -> {
            if (!updating && !event.getValueIsAdjusting() && stack.getSelectedValue() != null) {
                observe(stack.getSelectedValue().callId);
            }
        });
        scope.addActionListener(event -> {
            if (!updating && session != null) changeScope((HistorySession.Scope) scope.getSelectedItem());
        });
        jumpId.addActionListener(event -> jumpFromField());
        filter.addActionListener(event -> applyFilter()); line.addActionListener(event -> applyFilter());
        bind("alt LEFT", "previous", () -> move(-1));
        bind("alt RIGHT", "next", () -> move(1));
        bind("alt HOME", "first", this::first);
        bind("alt END", "last", this::last);
        bind("alt BACK_SPACE", "back", this::back);
        bind("alt G", "jump", () -> jumpId.requestFocusInWindow());
    }

    private static void button(JPanel panel, String text, Runnable action) {
        JButton button = new JButton(text); button.addActionListener(event -> action.run()); panel.add(button);
    }
    private void bind(String stroke, String name, Runnable action) {
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(stroke), name);
        getActionMap().put(name, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { action.run(); }
        });
    }

    void open(Path directory, Consumer<RequestTrace> loaded) {
        reset();
        if (closed) return;
        position.setText("Loading local recording...");
        long token = version;
        SwingWorker<HistorySession, Void> task = new SwingWorker<>() {
            @Override protected HistorySession doInBackground() throws Exception {
                return new HistorySession(new HistoryIndex(new RecordingRepository().open(directory)));
            }
            @Override protected void done() {
                if (closed || token != version || isCancelled()) return;
                try {
                    session = get(); worker = null;
                    diagnostics.setText(String.join("\n", session.index.trace.diagnostics));
                    loaded.accept(session.index.trace);
                    render();
                } catch (Exception exception) { loadFailure(exception); }
            }
        };
        worker = task; task.execute();
    }

    private void loadFailure(Exception exception) {
        Throwable cause = exception.getCause() == null ? exception : exception.getCause();
        if (!(cause instanceof CancellationException)) position.setText("Cannot open recording: " + cause.getMessage());
    }
    void reset() {
        cancelWork(); session = null; displayed = List.of(); source.clear(); selectedCall.accept(0L);
        updating = true;
        try {
            frames.setModel(new FramesModel(displayed)); stackModel.clear();
            variables.setModel(VariableTree.model(List.of()));
            filter.setText(""); line.setText(""); jumpId.setText(""); scope.setSelectedItem(HistorySession.Scope.REQUEST);
            diagnostics.setText(""); position.setText("Select a recording"); provenance.setText("Variables not captured");
            navigation.setText("Source is resolved against the current checkout; version is unverified.");
        } finally { updating = false; }
    }
    private void cancelWork() { version++; if (worker != null) { worker.cancel(true); worker = null; } }
    void cancelLoading() { cancelWork(); position.setText("Loading cancelled; current history retained"); }
    @Override public void close() { reset(); closed = true; }

    void jump(long id) {
        if (session == null) return;
        cancelWork();
        List<FrameSnapshot> before = session.visible();
        if (!session.jump(id)) { position.setText("Snapshot #" + id + " was not captured; position unchanged"); return; }
        boolean expanded = before != session.visible();
        render();
        if (expanded) position.setText(position.getText() + " · Jump cleared filters; showing entire request");
    }
    private void jumpFromField() {
        try { jump(Long.parseLong(jumpId.getText().trim())); }
        catch (NumberFormatException exception) { position.setText("Enter a numeric snapshot ID"); }
    }
    void selectCall(CallNode call) {
        if (session == null || call == null) return;
        cancelWork();
        if (session.selectCall(call.callId)) { filter.setText(""); line.setText(""); }
        render();
    }
    void observe(long callId) { if (session != null) { cancelWork(); session.observe(callId); render(); } }
    void move(int delta) { if (session != null) { cancelWork(); session.move(delta); render(); } }
    void first() { if (session != null) { cancelWork(); session.first(); render(); } }
    void last() { if (session != null) { cancelWork(); session.last(); render(); } }
    void back() { if (session != null) { cancelWork(); session.back(); filter.setText(""); line.setText(""); render(); } }
    void changeScope(HistorySession.Scope value) {
        transform(copy -> copy.setScope(value));
    }
    private void applyFilter() {
        int sourceLine;
        try { sourceLine = line.getText().trim().isEmpty() ? -1 : Integer.parseInt(line.getText().trim()); }
        catch (NumberFormatException exception) { position.setText("Line must be a number"); return; }
        if (sourceLine == 0 || sourceLine < -1) { position.setText("Line must be positive or empty"); return; }
        String text = filter.getText();
        transform(copy -> copy.filter(text, sourceLine));
    }
    private void transform(Consumer<HistorySession> operation) {
        if (session == null) return;
        cancelWork();
        HistorySession copy = session.copy();
        long token = version;
        position.setText("Filtering recorded snapshots...");
        SwingWorker<HistorySession, Void> task = new SwingWorker<>() {
            @Override protected HistorySession doInBackground() { operation.accept(copy); return copy; }
            @Override protected void done() {
                if (closed || token != version || isCancelled()) return;
                try { session = get(); worker = null; render(); }
                catch (Exception exception) { loadFailure(exception); }
            }
        };
        worker = task; task.execute();
    }

    private void render() {
        if (session == null) return;
        updating = true;
        try {
            scope.setSelectedItem(session.scope());
            filter.setText(session.filterText());
            line.setText(session.sourceLine() < 0 ? "" : Integer.toString(session.sourceLine()));
            if (displayed != session.visible()) {
                displayed = session.visible(); frames.setModel(new FramesModel(displayed));
            }
            FrameSnapshot cursor = session.cursor();
            int row = cursor == null ? -1 : java.util.Collections.binarySearch(displayed, cursor,
                java.util.Comparator.comparingLong(frame -> frame.snapshotId));
            frames.setSelectedIndex(row >= 0 ? row : -1);
            if (row >= 0) frames.ensureIndexIsVisible(row);
            stackModel.clear();
            for (HistoryIndex.StackLayer layer : session.index.stack(cursor)) stackModel.addElement(layer);
            for (int i = 0; i < stackModel.size(); i++) {
                if (stackModel.get(i).callId == session.observedCallId()) stack.setSelectedIndex(i);
            }
            position.setText((cursor == null ? "No line snapshots for selected call" : "Cursor #" + cursor.snapshotId
                + " · observing call #" + session.observedCallId()) + " · " + displayed.size() + " visible snapshots"
                + (cursor != null && row < 0 ? " · cursor outside filter" : ""));
            FrameSnapshot observed = session.observedSnapshot();
            variables.setModel(VariableTree.model(observed == null ? List.of() : observed.variables));
            String details = observed == null ? "Variables not captured for this stack layer"
                : (cursor != null && observed.snapshotId == cursor.snapshotId ? "Captured state" : "Latest previously captured state")
                    + " · snapshot #" + observed.snapshotId + " · +" + observed.offsetNanos + " ns · " + observed
                    + (cursor == null ? "" : " · age " + Math.max(0, cursor.offsetNanos - observed.offsetNanos) + " ns");
            provenance.setText(details); provenance.setToolTipText(details);
            CallNode call = session.index.trace.calls.get(session.observedCallId());
            source.clear();
            if (call != null) {
                try {
                    navigation.setText("Resolving historical source...");
                    source.navigate(call, observed == null ? -1 : observed.line, message -> {
                        navigation.setText("Historical position · " + message + " · Current source version unverified");
                        navigation.setToolTipText(navigation.getText());
                    });
                } catch (RuntimeException unavailable) {
                    navigation.setText("Source navigation unavailable; captured data remains readable");
                }
            } else navigation.setText("Historical source unavailable; captured data remains readable");
            navigation.setToolTipText(navigation.getText());
            selectedCall.accept(session.observedCallId());
        } finally { updating = false; }
    }

    // Package-visible state used by offline integration tests without any IDE or target JVM.
    HistorySession session() { return session; }
    String provenance() { return provenance.getText(); }
    private static final class FramesModel extends AbstractListModel<FrameSnapshot> {
        private final List<FrameSnapshot> items;
        FramesModel(List<FrameSnapshot> items) { this.items = items; }
        @Override public int getSize() { return items.size(); }
        @Override public FrameSnapshot getElementAt(int index) { return items.get(index); }
    }
}
