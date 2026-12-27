package com.github.redebug.plugin;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

final class TraceInsightsPanel extends JPanel implements AutoCloseable {
    private final DefaultListModel<CallNode> slow = new DefaultListModel<>(), failed = new DefaultListModel<>();
    private final JTextArea comparison = new JTextArea();
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel comparePage = new JPanel(new BorderLayout());
    private final JButton changeLink = new JButton();
    private Consumer<Long> navigateChange;
    private Long changeSnapshot;
    private final JLabel comparisonDirection = new JLabel();
    private final JTextField methodFilter = new JTextField(16);
    private final JCheckBox failuresOnly = new JCheckBox();
    private final JList<RecordingAnalysis.Difference> differences = new JList<>();
    private final JButton openFailure = ReDebugBundle.button("Open failure");
    private List<RecordingAnalysis.Difference> comparisonRows = List.of();
    private Consumer<CallNode> navigate = call -> {};
    private long version;
    private RequestTrace trace;
    private final JList<ScenarioSql.Entry> sql = new JList<>();
    private final JLabel sqlStatus = new JLabel();

    TraceInsightsPanel(Consumer<CallNode> select) {
        super(new BorderLayout());
        ReDebugBundle.tab(tabs, "Slowest calls", list(slow, select));
        ReDebugBundle.tab(tabs, "Exception paths", list(failed, select));
        var jdbc = new JPanel(new BorderLayout());
        jdbc.add(sqlStatus, BorderLayout.NORTH);
        jdbc.add(new JScrollPane(sql), BorderLayout.CENTER);
        sql.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || trace == null || sql.getSelectedValue() == null) return;
            var call = trace.calls.get(sql.getSelectedValue().callId());
            if (call != null) select.accept(call);
        });
        tabs.addTab("JDBC", jdbc);
        ReDebugUi.readOnly(comparison); comparison.setLineWrap(true); comparison.setWrapStyleWord(true);
        ReDebugBundle.text(failuresOnly, "Increased failures only");
        ReDebugBundle.accessible(methodFilter, "Method filter");
        JPanel filters = ReDebugUi.row();
        filters.add(ReDebugUi.label("Method filter", methodFilter));
        filters.add(methodFilter);
        filters.add(failuresOnly);
        filters.add(openFailure);
        JPanel header = new JPanel(new BorderLayout());
        header.add(comparisonDirection, BorderLayout.NORTH);
        header.add(filters, BorderLayout.CENTER);
        header.add(changeLink, BorderLayout.SOUTH);
        changeLink.setVisible(false);
        changeLink.addActionListener(event -> {
            if (navigateChange != null && changeSnapshot != null) navigateChange.accept(changeSnapshot);
        });
        comparePage.add(header, BorderLayout.NORTH);
        differences.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        differences.setFixedCellHeight(26);
        differences.setPrototypeCellValue(new RecordingAnalysis.Difference("Example.method", 0, 0, 0, "", null));
        differences.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                RecordingAnalysis.Difference row = (RecordingAnalysis.Difference) value;
                return super.getListCellRendererComponent(list, String.format(java.util.Locale.ROOT,
                    "%+d / %+d / %+.3f ms · %s", row.callDelta(), row.failureIncrease(), row.nanosDelta() / 1_000_000d,
                    row.method()), index, selected, focus);
            }
        });
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, ReDebugUi.scroll(differences), ReDebugUi.scroll(comparison));
        split.setResizeWeight(0.55);
        comparePage.add(split, BorderLayout.CENTER);
        ReDebugBundle.tab(tabs, "Compare recordings", comparePage);
        differences.addListSelectionListener(event -> {
            RecordingAnalysis.Difference row = differences.getSelectedValue();
            openFailure.setVisible(row != null && row.failure() != null);
            if (row != null) showDetails(row.details());
        });
        openFailure.setVisible(false);
        openFailure.addActionListener(event -> {
            RecordingAnalysis.Difference row = differences.getSelectedValue();
            if (row != null && row.failure() != null) navigate.accept(row.failure());
        });
        differences.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "openFailure");
        differences.getActionMap().put("openFailure", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { { if (openFailure.isVisible()) openFailure.doClick(); } }
        });
        differences.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                int row = differences.locationToIndex(event.getPoint());
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                    && row >= 0 && differences.getCellBounds(row, row).contains(event.getPoint())) { if (openFailure.isVisible()) openFailure.doClick(); }
            }
        });
        failuresOnly.addActionListener(event -> filterDifferences());
        methodFilter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { filterDifferences(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { filterDifferences(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { filterDifferences(); }
        });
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
        sql.setListData(new ScenarioSql.Entry[0]);
        sqlStatus.setText("");
        if (trace == null) return;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> ScenarioSql.read(trace.directory))
            .thenAccept(result -> SwingUtilities.invokeLater(() -> {
                if (version != token) return;
                sqlStatus.setText(result.statements().size() + " JDBC events · offset from start · # groups identical SQL"
                    + (result.partial() ? " · partial" : ""));
                sql.setListData(result.statements().toArray(ScenarioSql.Entry[]::new));
            }));
        java.util.concurrent.CompletableFuture.supplyAsync(() -> List.of(RecordingAnalysis.slowest(trace), RecordingAnalysis.failures(trace)))
            .thenAccept(result -> SwingUtilities.invokeLater(() -> {
                if (version != token) return;
                slow.addAll(result.get(0)); failed.addAll(result.get(1));
            }));
    }
    void firstChange(RecordingAnalysis.FirstChange change, Consumer<Long> navigate) {
        navigateChange = navigate;
        changeSnapshot = change.snapshot();
        ReDebugBundle.raw(changeLink, ReDebugBundle.message(change.message()) +
            (change.detail().isEmpty() ? "" : " · " + change.detail()));
        changeLink.setEnabled(changeSnapshot != null);
        changeLink.setVisible(true);
    }

    void comparison(String message) {
        changeLink.setVisible(false);
        comparisonRows = List.of();
        ReDebugBundle.raw(comparisonDirection, "");
        filterDifferences();
        ReDebugBundle.text(comparison, message);
        tabs.setSelectedComponent(comparePage);
    }

    void comparison(String direction, List<RecordingAnalysis.Difference> rows, Consumer<CallNode> navigate) {
        ReDebugBundle.raw(comparisonDirection, direction);
        this.navigate = navigate;
        comparisonRows = rows;
        filterDifferences();
    }

    private void filterDifferences() {
        String query = methodFilter.getText().trim().toLowerCase(java.util.Locale.ROOT);
        boolean increasedOnly = failuresOnly.isSelected();
        List<RecordingAnalysis.Difference> visible = comparisonRows.stream()
            .filter(row -> !increasedOnly || row.failureIncrease() > 0)
            .filter(row -> row.method().toLowerCase(java.util.Locale.ROOT).contains(query)).toList();
        differences.clearSelection();
        differences.setListData(visible.toArray(RecordingAnalysis.Difference[]::new));
        if (visible.isEmpty()) ReDebugBundle.text(comparison, "No matching differences");
        else differences.setSelectedIndex(0);
    }

    private void showDetails(String text) {
        ReDebugBundle.content(comparison, ReDebugBundle.parts(
            ReDebugBundle.term("Comparison: calls / failures / inclusive time. Variable comparison uses the first captured frame of the first call per method; concurrent calls may not correspond."),
            "\n", text));
        comparison.setCaretPosition(0);
    }
    @Override public void close() { version++; trace = null; slow.clear(); failed.clear(); }
}
