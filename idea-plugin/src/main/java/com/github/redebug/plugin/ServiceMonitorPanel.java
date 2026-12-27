package com.github.redebug.plugin;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.*;

/** Online-only service controls. No polling is permitted while browsing offline history. */
final class ServiceMonitorPanel extends JPanel implements AutoCloseable {
    private final AgentServiceMonitor monitor = new AgentServiceMonitor();
    private final Services model = new Services();
    private final JTable table = new JTable(model);
    private final JLabel summary = ReDebugBundle.label("Discover running applications to monitor their recorders.");
    private final JLabel authHelp = new JLabel();
    private final JTextArea results = new JTextArea(3, 30);
    private final JCheckBox autoRefresh = ReDebugBundle.checkBox("Refresh service status every 5 seconds", true);
    private final Timer timer = new Timer(5000, event -> refresh(false));
    private final Supplier<Path> directory;
    private final Supplier<RecorderSettings.Data> settings;
    private final BooleanSupplier save;
    private final Consumer<ReDebugBundle.Presentation> status;
    private final Runnable recordingAvailable;
    private SwingWorker<?, ?> scan, command;
    private long generation;
    private boolean active, closed;

    ServiceMonitorPanel(Supplier<Path> directory, Supplier<RecorderSettings.Data> settings, BooleanSupplier save, Consumer<ReDebugBundle.Presentation> status) {
        this(directory, settings, save, status, () -> {});
    }

    ServiceMonitorPanel(Supplier<Path> directory, Supplier<RecorderSettings.Data> settings, BooleanSupplier save,
                        Consumer<ReDebugBundle.Presentation> status, Runnable recordingAvailable) {
        super(new BorderLayout(0, 6));
        this.recordingAvailable = recordingAvailable;
        this.directory = directory; this.settings = settings; this.save = save; this.status = status;
        JPanel heading = ReDebugUi.stack();
        JPanel actions = ReDebugUi.row();
        button(actions, "Discover processes", () -> refresh(true, true));
        button(actions, "Check Agent", () -> refresh(true, true));
        button(actions, "Prepare selected", () -> control("prepare", false));
        button(actions, "Record next request", () -> control(true, false));
        button(actions, "Start continuous recording", () -> control("start", false));
        button(actions, "Stop recording", () -> control("stop", false));
        button(actions, "Record all services", () -> control(true, true));
        button(actions, "Disarm all services", () -> control(false, true));
        heading.add(actions);
        JPanel options = ReDebugUi.row(); options.add(autoRefresh);
        heading.add(options);
        heading.add(authHelp);
        authHelp.setVisible(false);
        summary.setBorder(BorderFactory.createEmptyBorder(0, 6, 4, 6));
        heading.add(summary); add(heading, BorderLayout.NORTH);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setAutoCreateRowSorter(true); table.setRowHeight(28); table.setFillsViewportHeight(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        ReDebugBundle.accessible(table, "Spring Boot services");
        int[] widths = {180, 120, 80, 95, 110, 200, 240};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        JScrollPane rows = ReDebugUi.scroll(table); rows.setPreferredSize(new Dimension(400, 160));
        add(rows, BorderLayout.CENTER);
        ReDebugUi.readOnly(results); results.setLineWrap(true); results.setWrapStyleWord(true);
        ReDebugBundle.text(results, "Select one or more services to control their recorders.\nDisarm cancels waiting recordings; active requests continue to finish.");
        ReDebugBundle.tooltip(table, "Use Ctrl/Cmd-click or Shift-click to select multiple services. Commands target the selected process instances.");
        JScrollPane log = ReDebugUi.scroll(results); log.setPreferredSize(new Dimension(400, 74));
        add(log, BorderLayout.SOUTH);
        ReDebugBundle.table(table);
        table.setDefaultRenderer(Object.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(table, value, selected, focus, row, column);
                if (table.convertColumnIndexToModel(column) == 4) setText(ReDebugBundle.message(String.valueOf(value)));
                if (table.convertColumnIndexToModel(column) == 6) setText(preparationDetail(String.valueOf(value)));
                return this;
            }
        });
        ReDebugBundle.register(this);
        autoRefresh.addActionListener(event -> { if (active && autoRefresh.isSelected()) timer.start(); else timer.stop(); });
    }

    void setActive(boolean value) {
        if (closed || active == value) return;
        active = value;
        if (active) { refresh(false); if (autoRefresh.isSelected()) timer.start(); }
        else { timer.stop(); generation++; if (scan != null) scan.cancel(true); scan = null; }
    }

    List<AgentEndpoint> selected() {
        return java.util.Arrays.stream(table.getSelectedRows()).map(table::convertRowIndexToModel)
            .mapToObj(row -> model.rows.get(row).endpoint()).toList();
    }

    void refresh(boolean saveFirst) { refresh(saveFirst, false); }

    /**
     * User actions restart an in-flight check; the timer must instead skip it, otherwise a
     * slow service would be cancelled and restarted every auto-refresh interval.
     */
    private void refresh(boolean saveFirst, boolean restart) {
        if (!active || closed || (saveFirst && !save.getAsBoolean())) return;
        if (scan != null && !restart) return;
        if (scan != null) { scan.cancel(true); scan = null; }
        final Path root;
        final RecorderSettings.Data snapshot = AgentControlClient.snapshot(settings.get());
        try { root = directory.get(); } catch (RuntimeException invalid) { status.accept(ReDebugBundle.term(invalid.getMessage())); return; }
        long version = ++generation;
        ReDebugBundle.text(summary, "Checking local services…");
        SwingWorker<List<AgentServiceMonitor.Service>, Void> task = new SwingWorker<>() {
            @Override protected List<AgentServiceMonitor.Service> doInBackground() throws Exception { return monitor.scan(root, snapshot); }
            @Override protected void done() {
                if (closed || isCancelled() || version != generation) return;
                scan = null;
                try {
                    if (!root.equals(directory.get()) || !snapshot.token.equals(settings.get().token)) return;
                    List<AgentServiceMonitor.Service> services = get();
                    Set<String> selection = selected().stream().map(AgentEndpoint::instance).collect(Collectors.toSet());
                    boolean completed = services.stream().anyMatch(service -> !service.lastRecording().isEmpty()
                        && model.rows.stream().filter(old -> old.endpoint().instance().equals(service.endpoint().instance()))
                            .noneMatch(old -> old.lastRecording().equals(service.lastRecording())));
                    authHelp.setVisible(services.stream().anyMatch(s -> s.detail() != null && s.detail().contains("Agent token mismatch")));
                    authHelp.setText(ReDebugBundle.language() == ReDebugBundle.Language.CHINESE
                        ? "<html>Agent 令牌不匹配。共享目录只能查看录制。请在启动应用的项目中控制，或从当前项目重启应用。</html>"
                        : "<html>Agent token mismatch. Control from the launching project or restart the application here. Shared recordings are read-only.</html>");
                    model.rows = services; model.fireTableDataChanged(); table.clearSelection();
                    for (int row = 0; row < services.size(); row++) if (selection.contains(services.get(row).endpoint().instance())) {
                        int viewRow = table.convertRowIndexToView(row); table.addRowSelectionInterval(viewRow, viewRow);
                    }
                    ReDebugBundle.text(summary, "%s services · %s connected · %s selected", services.size(),
                        services.stream().filter(service -> !service.state().equals("unavailable")).count(), selected().size());
                    // Only notify; offline record loading stays under the user's Refresh action.
                    if (completed) {
                        recordingAvailable.run();
                        status.accept(ReDebugBundle.term("New service recording available. Refresh local recordings to browse it."));
                    }
                } catch (Exception failure) { ReDebugBundle.text(summary, "Cannot refresh services: %s", failure.getMessage()); }
            }
        };
        scan = task; task.execute();
    }

    private void control(boolean arm, boolean all) { control(arm ? "arm" : "disarm", all); }
    private void control(String action, boolean all) {
        if (!active || closed) return;
        boolean stopping = action.equals("stop") || action.equals("disarm");
        // Invalid drafts must not prevent stopping the recorder already running on a selected service.
        if (!stopping && !save.getAsBoolean()) return;
        if (command != null) {
            if (!action.equals("disarm") && !action.equals("stop")) return;
            command.cancel(true); command = null;
        }
        List<AgentEndpoint> targets = all ? model.rows.stream().map(AgentServiceMonitor.Service::endpoint).toList() : selected();
        RecorderSettings.Data snapshot = AgentControlClient.snapshot(settings.get());
        if (targets.isEmpty()) {
            status.accept(ReDebugBundle.term("Select service rows first. Start applications with Automatic control port, then Discover processes.")); return;
        }
        if (scan != null) { scan.cancel(true); scan = null; }
        generation++;
        ReDebugBundle.text(results, action.equals("prepare") ? "Preparing %s services…" : (action.equals("arm") || action.equals("start")) ? "Preparing and arming %s services…" : "Disarming %s services…", targets.size());
        SwingWorker<List<AgentServiceMonitor.Result>, AgentServiceMonitor.Result> task = new SwingWorker<>() {
            private final java.util.List<AgentServiceMonitor.Result> finished = new java.util.ArrayList<>();
            @Override protected List<AgentServiceMonitor.Result> doInBackground() throws Exception {
                return AgentServiceMonitor.command(targets, snapshot, action, item -> publish(item)).call();
            }
            @Override protected void process(List<AgentServiceMonitor.Result> chunks) {
                if (closed || isCancelled() || command != this) return;
                finished.addAll(chunks);
                StringBuilder text = new StringBuilder();
                for (var item : finished) {
                    text.append(item.endpoint().name()).append(" · PID ").append(item.endpoint().pid()).append(" · ")
                        .append(item.success() ? ReDebugBundle.message(item.message()) : ReDebugBundle.message("FAILED: %s", item.message())).append("\n");
                }
                text.append(finished.size()).append(" / ").append(targets.size());
                ReDebugBundle.raw(results, text.toString());
            }
            @Override protected void done() {
                if (closed || isCancelled()) return;
                command = null;
                try {
                    List<AgentServiceMonitor.Result> result = get();
                    java.util.List<Object> lines = new java.util.ArrayList<>();
                    for (var item : result) {
                        if (!lines.isEmpty()) lines.add("\n");
                        lines.add(item.endpoint().name() + " · PID " + item.endpoint().pid() + " · ");
                        lines.add(item.success() ? ReDebugBundle.term(item.message()) : ReDebugBundle.term("FAILED: %s", item.message()));
                    }
                    ReDebugBundle.content(results, new ReDebugBundle.Text(lines));
                    results.setCaretPosition(0);
                    status.accept(ReDebugBundle.term("%s/%s service commands succeeded", result.stream().filter(AgentServiceMonitor.Result::success).count(), result.size()));
                } catch (Exception failure) { ReDebugBundle.text(results, "Service command interrupted: %s", failure.getMessage()); }
                if (active) refresh(false);
            }
        };
        command = task; task.execute();
    }

    private static String preparationDetail(String value) {
        var match = java.util.regex.Pattern.compile("Instrumentation (\\w+) · (\\d+) classes · (\\d+)ms").matcher(value);
        return match.matches() ? ReDebugBundle.message("Instrumentation %s · %s classes · %sms", ReDebugBundle.message(match.group(1)), match.group(2), match.group(3)) : value;
    }

    private static void button(JPanel panel, String text, Runnable action) {
        JButton button = ReDebugBundle.button(text); button.addActionListener(event -> action.run()); panel.add(button);
    }
    @Override public void close() {
        ReDebugBundle.unregister(this); closed = true; active = false; generation++; timer.stop();
        if (scan != null) scan.cancel(true); if (command != null) command.cancel(true);
        monitor.close();
    }
    private static final class Services extends AbstractTableModel {
        private List<AgentServiceMonitor.Service> rows = List.of();
        private final String[] columns = {"Service", "Module", "PID", "Control port", "Recorder", "Main class", "Preparation / last error"};
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public Object getValueAt(int row, int column) {
            AgentServiceMonitor.Service service = rows.get(row); AgentEndpoint endpoint = service.endpoint();
            return switch (column) {
                case 0 -> endpoint.name(); case 1 -> endpoint.module(); case 2 -> endpoint.pid();
                case 3 -> endpoint.port(); case 4 -> service.state(); case 5 -> endpoint.mainClass(); default -> service.detail();
            };
        }
    }
}
