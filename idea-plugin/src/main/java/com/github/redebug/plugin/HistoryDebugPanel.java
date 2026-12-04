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
    private final JLabel banner = ReDebugUi.hint("Read-only history · Recorded data");
    private final JLabel position = ReDebugBundle.label("Select a recording");
    private final JLabel exception = new JLabel();
    private final JLabel provenance = ReDebugBundle.label("Variables not captured");
    private final JLabel navigation = ReDebugBundle.label("Source is resolved against the current checkout; version is unverified.");
    private final JTextArea diagnostics = new JTextArea(2, 50);
    private final JScrollPane diagnosticsScroll = ReDebugUi.scroll(diagnostics);
    private final VariableTimelinePanel variableTimeline = new VariableTimelinePanel(this::jump);
    private final JTextArea differences = new JTextArea();
    private final JTabbedPane timeline = new JTabbedPane();
    private final JTextField jumpId = new JTextField(8);
    private final JTextField filter = new JTextField(16);
    private final JTextField line = new JTextField(5);
    private final JComboBox<HistorySession.Scope> scope = new JComboBox<>(HistorySession.Scope.values());
    private HistorySession session;
    private HistorySessionController controller;
    private List<FrameSnapshot> displayed = List.of();
    private SwingWorker<?, ?> worker;
    private SwingWorker<?, ?> variableWorker;
    private SwingWorker<ReDebugBundle.Text, Void> differenceWorker;
    private long version;
    private boolean updating;
    private final Timer filterDelay = new Timer(250, event -> applyFilter());
    private boolean closed;

    HistoryDebugPanel(SourceNavigation source, Consumer<Long> selectedCall) {
        super(new BorderLayout(4, 4));
        setBorder(BorderFactory.createEmptyBorder(6, 4, 4, 4));
        ReDebugUi.scope(scope);
        this.source = source; this.selectedCall = selectedCall;
        JPanel heading = ReDebugUi.stack();
        banner.setToolTipText(banner.getText());
        banner.setBorder(BorderFactory.createEmptyBorder(2, 6, 4, 6));
        heading.add(banner);
        JPanel actions = new JPanel(new WrappingFlowLayout());
        JPanel advancedNavigation = new JPanel(new WrappingFlowLayout());
        button(advancedNavigation, "First", this::first);
        button(actions, "Previous", () -> move(-1));
        button(actions, "Next", () -> move(1));
        button(advancedNavigation, "Last", this::last);
        button(advancedNavigation, "Back", this::back);
        advancedNavigation.add(scope);
        heading.add(actions);
        actions.add(ReDebugUi.label("Snapshot ID", jumpId)); actions.add(jumpId);
        button(advancedNavigation, "Cancel loading", this::cancelLoading);
        JPanel search = new JPanel(new WrappingFlowLayout());
        search.add(ReDebugUi.label("Class / method", filter)); search.add(filter);
        search.add(ReDebugUi.label("Line", line)); search.add(line);
        filterDelay.setRepeats(false);
        var filterListener = new javax.swing.event.DocumentListener() {
            private void changed() { if (!updating) filterDelay.restart(); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { changed(); }
        };
        filter.getDocument().addDocumentListener(filterListener);
        line.getDocument().addDocumentListener(filterListener);
        button(search, "Clear filters", () -> {
            filter.setText("");
            line.setText("");
        });
        JPanel debugging = new JPanel(new WrappingFlowLayout());
        JTextField variable = new JTextField(12);
        button(debugging, "Step over", () -> transform(HistorySession::stepOver));
        button(debugging, "Step out", () -> transform(HistorySession::stepOut));
        button(debugging, "Next exception", () -> transform(HistorySession::nextException));
        debugging.add(ReDebugUi.label("Variable", variable)); debugging.add(variable);
        button(debugging, "Variable timeline", () -> {
            if (session != null) { variableTimeline.open(session.copy(), variable.getText()); timeline.setSelectedIndex(2); }
        });
        button(debugging, "Next change", () -> { String name = variable.getText(); transform(copy -> copy.nextChange(name)); });
        button(debugging, "Captured differences", this::showDifferences);
        JPanel extra = ReDebugUi.stack();
        extra.add(advancedNavigation);
        extra.add(search); extra.add(debugging);
        JScrollPane extraScroll = new JScrollPane(extra, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        extraScroll.setBorder(BorderFactory.createEmptyBorder());
        extraScroll.setPreferredSize(new Dimension(320, 140));
        extraScroll.setVisible(false);
        actions.add(ReDebugUi.disclosure("Filters and debug navigation", extraScroll, heading));
        heading.add(extraScroll);
        position.setBorder(BorderFactory.createEmptyBorder(3, 6, 5, 6));
        position.addPropertyChangeListener("text", event -> position.setToolTipText(position.getText()));
        heading.add(position);
        JScrollPane headingScroll = new JScrollPane(heading, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER) {
            @Override public Dimension getPreferredSize() {
                Dimension preferred = super.getPreferredSize();
                return new Dimension(preferred.width, Math.min(preferred.height, extraScroll.isVisible() ? 200 : 60));
            }
        };
        headingScroll.setBorder(BorderFactory.createEmptyBorder());
        exception.setBorder(BorderFactory.createEmptyBorder(4, 6, 6, 6));
        exception.setVisible(false);
        JPanel header = new JPanel(new BorderLayout());
        header.add(headingScroll, BorderLayout.CENTER);
        header.add(exception, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        setMinimumSize(new Dimension(220, 180));
        frames.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        stack.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        frames.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                FrameSnapshot frame = (FrameSnapshot) value;
                CallNode call = session == null ? null : session.index.trace.calls.get(frame.callId);
                ReDebugBundle.raw(label, "#" + frame.snapshotId + " · +" + String.format("%.3f", frame.offsetNanos / 1_000_000d)
                    + " ms · " + (call == null ? "[missing call #" + frame.callId + "]" : call.threadLabel() + " · " + call.label())
                    + " · " + frame);
                boolean failure = session != null && ExceptionFramePresentation.isExceptionFrame(session.index, frame);
                if (failure) ReDebugBundle.raw(label, "[" + ReDebugBundle.message("Exception exit · last captured state") + "] " + label.getText());
                ExceptionFramePresentation.decorate(label, failure, selected, call);
                return label;
            }
        });
        // Avoid measuring every row in a large recording on the event thread.
        stack.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                HistoryIndex.StackLayer layer = (HistoryIndex.StackLayer) value;
                boolean failure = layer.call != null && layer.call.failed;
                if (failure) ReDebugBundle.raw(label, "[" + ReDebugBundle.message("Exception exit") + "] " + layer);
                ExceptionFramePresentation.decorate(label, failure, selected, layer.call);
                return label;
            }
        });
        frames.setFixedCellHeight(26); frames.setFixedCellWidth(700);
        variables.setComponentPopupMenu(new JPopupMenu() {
            @Override public void show(java.awt.Component owner, int x, int y) {
                var path = variables.getSelectionPath();
                FrameSnapshot snapshot = session == null ? null : session.observedSnapshot();
                if (snapshot == null || path == null || path.getPathCount() != 2) return;
                int index = variables.getModel().getIndexOfChild(path.getPathComponent(0), path.getLastPathComponent());
                if (index < 0 || index >= snapshot.variables.size()) return;
                String name = snapshot.variables.get(index).name;
                removeAll();
                JMenuItem next = new JMenuItem(ReDebugBundle.message("Next change"));
                next.addActionListener(event -> transform(copy -> copy.nextChange(name)));
                add(next);
                super.show(owner, x, y);
            }
        });
        variables.setRootVisible(false); variables.setShowsRootHandles(true);
        JPanel values = new JPanel(new BorderLayout());
        provenance.setBorder(BorderFactory.createEmptyBorder(3, 6, 5, 6));
        values.add(provenance, BorderLayout.NORTH);
        values.add(ReDebugUi.scroll(variables), BorderLayout.CENTER);
        ReDebugBundle.tab(timeline, "Snapshots", ReDebugUi.scroll(frames));
        ReDebugUi.readOnly(differences); differences.setLineWrap(true); differences.setWrapStyleWord(true);
        ReDebugBundle.text(differences, "Use Captured differences in Filters and debug navigation to compare snapshots.");
        ReDebugBundle.tab(timeline, "Changes", ReDebugUi.scroll(differences));
        ReDebugBundle.tab(timeline, "Variable timeline", variableTimeline);
        timeline.addChangeListener(event -> { if (timeline.getSelectedIndex() == 1) loadDifferences(); });
        PaneGroup body = new PaneGroup(false, true);
        body.addPane("Snapshot timeline", timeline);
        body.addPane("Call stack", ReDebugUi.scroll(stack));
        body.addPane("Variables", values);
        add(body, BorderLayout.CENTER);
        JPanel foot = new JPanel(new BorderLayout());
        ReDebugUi.readOnly(diagnostics); diagnostics.setLineWrap(true); diagnostics.setWrapStyleWord(true);
        diagnosticsScroll.setVisible(false);
        diagnostics.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void update() { diagnosticsScroll.setVisible(!diagnostics.getText().isBlank()); foot.revalidate(); }
            public void insertUpdate(javax.swing.event.DocumentEvent event) { update(); }
            public void removeUpdate(javax.swing.event.DocumentEvent event) { update(); }
            public void changedUpdate(javax.swing.event.DocumentEvent event) { update(); }
        });
        navigation.setBorder(BorderFactory.createEmptyBorder(4, 6, 0, 6));
        foot.add(diagnosticsScroll, BorderLayout.CENTER); foot.add(navigation, BorderLayout.SOUTH);
        add(foot, BorderLayout.SOUTH);
        frames.addListSelectionListener(event -> {
            if (!updating && !event.getValueIsAdjusting() && session != null && frames.getSelectedValue() != null) {
                cancelWork(); controller.update(history -> history.select(frames.getSelectedValue()));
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
        ReDebugBundle.register(this);
    }

    private static void button(JPanel panel, String text, Runnable action) {
        JButton button = ReDebugBundle.button(text); button.addActionListener(event -> action.run()); panel.add(button);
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
        ReDebugBundle.text(position, "Loading local recording...");
        long token = version;
        SwingWorker<HistorySession, Void> task = new SwingWorker<>() {
            @Override protected HistorySession doInBackground() throws Exception {
                return HistorySession.load(directory);
            }
            @Override protected void done() {
                if (closed || token != version || isCancelled()) return;
                try {
                    controller = new HistorySessionController(get());
                    controller.onChange(view -> { session = controller.copy(); render(); });
                    session = controller.copy(); worker = null;
                    ReDebugBundle.raw(diagnostics, String.join("\n", session.index.trace.diagnostics));
                    loaded.accept(session.index.trace);
                    render();
                } catch (Exception exception) { loadFailure(exception); }
            }
        };
        worker = task; task.execute();
    }

    private void loadFailure(Exception exception) {
        Throwable cause = exception.getCause() == null ? exception : exception.getCause();
        if (!(cause instanceof CancellationException)) ReDebugBundle.text(position, "Cannot open recording: %s", cause.getMessage());
    }
    void reset() {
        exception.setVisible(false); ReDebugBundle.raw(exception, "");
        filterDelay.stop();
        cancelWork(); variableTimeline.reset(); if (controller != null) { controller.close(); controller = null; } session = null; displayed = List.of(); source.clear(); selectedCall.accept(0L);
        updating = true;
        try {
            frames.setModel(new FramesModel(displayed)); stackModel.clear();
            variables.setModel(VariableTree.model(List.of()));
            ReDebugBundle.raw(filter, ""); ReDebugBundle.raw(line, ""); ReDebugBundle.raw(jumpId, ""); scope.setSelectedItem(HistorySession.Scope.REQUEST);
            ReDebugBundle.raw(differences, ""); timeline.setSelectedIndex(0);
            ReDebugBundle.raw(diagnostics, ""); ReDebugBundle.text(position, "Select a recording"); ReDebugBundle.text(provenance, "Variables not captured");
            ReDebugBundle.text(navigation, "Source is resolved against the current checkout; version is unverified.");
        } finally { updating = false; }
    }
    private void cancelWork() {
        version++;
        if (controller != null) controller.cancelTransform();
        variableTimeline.cancel();
        if (worker != null) { worker.cancel(true); worker = null; }
        if (variableWorker != null) { variableWorker.cancel(true); variableWorker = null; }
        if (differenceWorker != null) { differenceWorker.cancel(true); differenceWorker = null; }
    }
    void cancelLoading() { cancelWork(); ReDebugBundle.text(position, "Loading cancelled; current history retained"); }
    @Override public void close() { reset(); closed = true; ReDebugBundle.unregister(this); }

    void jump(long id) {
        if (session == null) return;
        cancelWork();
        List<FrameSnapshot> before = session.visible();
        if (session.index.get(id) == null) { ReDebugBundle.text(position, "Snapshot #%s was not captured; position unchanged", id); return; }
        controller.update(history -> history.jump(id));
        boolean expanded = before != session.visible();
        if (expanded) ReDebugBundle.text(position, "Jump cleared filters; showing entire request");
    }
    private void jumpFromField() {
        try { jump(Long.parseLong(jumpId.getText().trim())); }
        catch (NumberFormatException exception) { ReDebugBundle.text(position, "Enter a numeric snapshot ID"); }
    }
    void openFailure(CallNode failure) {
        if (session == null) return;
        CallNode current = session.index.trace.calls.get(failure.callId);
        if (current == null || !current.failed) return;
        FrameSnapshot frame = session.index.atOrBefore(current.callId, current.endSequence);
        if (frame == null) selectCall(current);
        else jump(frame.snapshotId);
    }

    void selectCall(CallNode call) {
        if (session == null || call == null) return;
        cancelWork();
        controller.update(history -> history.selectCall(call.callId));
    }
    void observe(long callId) { if (session != null) { cancelWork(); controller.update(history -> history.observe(callId)); } }
    void move(int delta) { if (session != null) { cancelWork(); controller.update(history -> history.move(delta)); } }
    void first() { if (session != null) { cancelWork(); controller.update(HistorySession::first); } }
    void last() { if (session != null) { cancelWork(); controller.update(HistorySession::last); } }
    void back() { if (session != null) { cancelWork(); controller.update(HistorySession::back); } }
    void changeScope(HistorySession.Scope value) {
        transform(copy -> copy.setScope(value));
    }
    private void applyFilter() {
        filterDelay.stop();
        int sourceLine;
        try { sourceLine = line.getText().trim().isEmpty() ? -1 : Integer.parseInt(line.getText().trim()); }
        catch (NumberFormatException exception) { ReDebugBundle.text(position, "Line must be a number"); return; }
        if (sourceLine == 0 || sourceLine < -1) { ReDebugBundle.text(position, "Line must be positive or empty"); return; }
        String text = filter.getText();
        transform(copy -> copy.filter(text, sourceLine));
    }
    private void transform(Consumer<HistorySession> operation) {
        if (session == null) return;
        cancelWork();
        ReDebugBundle.text(position, "Filtering recorded snapshots...");
        controller.transform(operation, this::loadFailure);
    }

    private void render() {
        if (session == null) return;
        updating = true;
        try {
            scope.setSelectedItem(session.scope());
            if (!filterDelay.isRunning()) ReDebugBundle.raw(filter, session.filterText());
            if (!filterDelay.isRunning()) ReDebugBundle.raw(line, session.sourceLine() < 0 ? "" : Integer.toString(session.sourceLine()));
            if (displayed != session.visible()) {
                displayed = session.visible(); frames.setModel(new FramesModel(displayed));
            }
            ReDebugBundle.text(differences, "Use Captured differences to compare the current snapshot with its previous captured state.");
            FrameSnapshot cursor = session.cursor();
            if (!jumpId.hasFocus()) jumpId.setText(cursor == null ? "" : Long.toString(cursor.snapshotId));
            int row = cursor == null ? -1 : java.util.Collections.binarySearch(displayed, cursor,
                java.util.Comparator.comparingLong(frame -> frame.snapshotId));
            frames.setSelectedIndex(row >= 0 ? row : -1);
            if (row >= 0) frames.ensureIndexIsVisible(row);
            stackModel.clear();
            for (HistoryIndex.StackLayer layer : session.index.stack(cursor)) stackModel.addElement(layer);
            for (int i = 0; i < stackModel.size(); i++) {
                if (stackModel.get(i).callId == session.observedCallId()) stack.setSelectedIndex(i);
            }
            ReDebugBundle.text(position, "%s · %s visible snapshots%s", cursor == null
                ? ReDebugBundle.term("No line snapshots for selected call")
                : ReDebugBundle.term("Cursor #%s · observing call #%s", cursor.snapshotId, session.observedCallId()),
                displayed.size(), cursor != null && row < 0 ? ReDebugBundle.term(" · cursor outside filter") : "");
            FrameSnapshot observed = session.observedSnapshot();
            if (variableWorker != null) variableWorker.cancel(true);
            variables.setModel(VariableTree.model(List.of()));
            long token = version;
            if (observed != null) {
                variableWorker = new SwingWorker<javax.swing.tree.DefaultTreeModel, Void>() {
                    @Override protected javax.swing.tree.DefaultTreeModel doInBackground() { return VariableTree.model(observed.variables); }
                    @Override protected void done() {
                        if (closed || isCancelled() || token != version || session.observedSnapshot() != observed) return;
                        try { variables.setModel(get()); }
                        catch (Exception failure) { ReDebugBundle.text(diagnostics, "Recorded variables unavailable: %s", failure.getMessage()); }
                    }
                };
                variableWorker.execute();
            }
            if (observed == null) ReDebugBundle.text(provenance, "Variables not captured for this stack layer");
            else ReDebugBundle.text(provenance, "%s · snapshot #%s · +%s ns · %s%s",
                ReDebugBundle.term(cursor != null && observed.snapshotId == cursor.snapshotId ? "Captured state" : "Latest previously captured state"),
                observed.snapshotId, observed.offsetNanos, observed,
                cursor == null ? "" : ReDebugBundle.term(" · age %s ns", Math.max(0, cursor.offsetNanos - observed.offsetNanos)));
            provenance.setToolTipText(provenance.getText());
            CallNode call = session.index.trace.calls.get(session.observedCallId());
            exception.setVisible(call != null && call.failed);
            if (exception.isVisible()) {
                ReDebugBundle.text(exception, "Call ended with exception: %s", ExceptionFramePresentation.details(call));
                ExceptionFramePresentation.decorate(exception, true, false, call);
            }
            source.clear();
            if (call != null) {
                try {
                    ReDebugBundle.text(navigation, "Resolving historical source...");
                    source.navigate(call, observed == null ? -1 : observed.line, message -> {
                        ReDebugBundle.text(navigation, "Historical position · %s · Current source version unverified", ReDebugBundle.sourceMessage(message));
                        navigation.setToolTipText(navigation.getText());
                    });
                } catch (RuntimeException unavailable) {
                    ReDebugBundle.text(navigation, "Source navigation unavailable; captured data remains readable");
                }
            } else ReDebugBundle.text(navigation, "Historical source unavailable; captured data remains readable");
            navigation.setToolTipText(navigation.getText());
            selectedCall.accept(session.observedCallId());
            if (timeline.getSelectedIndex() == 1) loadDifferences();
        } finally { updating = false; }
    }

    private void showDifferences() {
        if (timeline.getSelectedIndex() != 1) timeline.setSelectedIndex(1);
        else loadDifferences();
    }

    private void loadDifferences() {
        if (session == null) return;
        if (differenceWorker != null) differenceWorker.cancel(true);
        HistorySession copy = session.copy(); long token = version;
        ReDebugBundle.text(differences, "Loading captured differences…");
        SwingWorker<ReDebugBundle.Text, Void> task = new SwingWorker<>() {
            @Override protected ReDebugBundle.Text doInBackground() { return copy.differenceText(); }
            @Override protected void done() {
                if (closed || isCancelled() || token != version) return;
                try {
                    ReDebugBundle.content(differences, get()); differences.setCaretPosition(0);
                } catch (Exception failure) { loadFailure(failure); }
            }
        };
        differenceWorker = task; task.execute();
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
