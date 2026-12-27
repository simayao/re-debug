package com.github.redebug.webstorm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Tool window: pages visited in the selected browser scenario, the requests each
 * page triggered, and a jump back to the backend implementation in IDEA.
 */
public final class ScenarioToolWindowPanel extends JPanel {
    private static final String CONNECTION = "redebug.webstorm.connection";
    private static final String[] PAGES = {"Page", "Event", "Method", "URL / action", "Status", "ms"};

    private final Project project;
    private final JBTextField connection = new JBTextField(16);
    private final JLabel status = new JLabel(" ");
    private final DefaultComboBoxModel<ScenarioItem> scenarios = new DefaultComboBoxModel<>();
    private final DefaultTableModel model = new DefaultTableModel(PAGES, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private final JTextArea stack = new JTextArea(6, 30);
    private final List<Row> rows = new ArrayList<>();
    private ScenarioClient client;
    private final JCheckBox follow = new JCheckBox("Follow Chrome");
    private final Timer poll = new Timer(1500, e -> pollSession());
    private boolean polling;
    private String lastState = "", sessionId = "";
    private final JCheckBox originalEntry = new JCheckBox("Original entry");
    private final ComboBox<ScenarioItem> chooser = new ComboBox<>(scenarios);
    private boolean replacingList;

    @Override public void addNotify() { super.addNotify(); poll.start(); }
    @Override public void removeNotify() { poll.stop(); super.removeNotify(); }

    private void pollSession() {
        if (polling || !follow.isSelected() || !isShowing() || project.isDisposed() || client == null) return;
        var source = client;
        polling = true;
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                var state = source.session();
                SwingUtilities.invokeLater(() -> {
                    if (project.isDisposed() || !isShowing() || client != source || !follow.isSelected()) return;
                    String id = text(state, "scenarioId");
                    String nextSession = text(state, "sessionId");
                    boolean changed = !sessionId.isEmpty() && !sessionId.equals(nextSession);
                    sessionId = nextSession;
                    String key = sessionId + ":" + text(state, "sequence");
                    if (changed) {
                        clearRows();
                        scenarios.removeAllElements();
                        refreshScenarios(id, key);
                        return;
                    }
                    if (id.isEmpty() || key.equals(lastState)) return;
                    ScenarioItem current = (ScenarioItem) scenarios.getSelectedItem();
                    if (current != null && current.id().equals(id)) load(current, key);
                    else refreshScenarios(id, key);
                });
            } catch (Exception failure) {
                SwingUtilities.invokeLater(() -> {
                    if (project.isDisposed() || client != source) return;
                    follow.setSelected(false);
                    status.setText("Live session unavailable. Check IDEA connection.");
                });
            } finally { SwingUtilities.invokeLater(() -> polling = false); }
        });
    }
    private long listVersion, loadVersion;
    private void clearRows() {
        loadVersion++;
        rows.clear();
        model.setRowCount(0);
        stack.setText("");
    }

    private record ScenarioItem(String id, long startedAt, JsonObject summary) {
        @Override public String toString() {
            return Instant.ofEpochMilli(startedAt > 0 ? startedAt : 0)
                .atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))
                + " · " + summary.get("requests").getAsInt() + " requests";
        }
    }

    /** One display row: a page header, or a request/frontend call/click line inside a page. */
    private record Row(JsonObject event, boolean pageHeader, String pageUrl) {}

    public ScenarioToolWindowPanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        connection.setText(PropertiesComponent.getInstance(project).getValue(CONNECTION, ""));
        stack.setEditable(false);
        stack.setLineWrap(true);
        stack.setWrapStyleWord(true);

        JButton connect = new JButton("Connect");
        connect.addActionListener(this::connect);
        JButton refresh = new JButton("Refresh");
        refresh.addActionListener(event -> refreshScenarios());
        chooser.addActionListener(event -> {
            if (!replacingList) load((ScenarioItem) chooser.getSelectedItem(), "");
        });
        JButton openBackend = new JButton("Open backend in IDEA");
        openBackend.addActionListener(event -> openBackend());
        JButton mcp = new JButton("AI MCP…");
        mcp.addActionListener(event -> WsMcpDialog.show(project, this));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 4));
        controls.add(connect);
        controls.add(connection);
        controls.add(refresh);
        controls.add(follow);
        follow.addActionListener(e -> {
            lastState = "";
            if (follow.isSelected() && ensureClient()) pollSession();
        });
        controls.add(chooser);
        JButton frontend = new JButton("Open frontend");
        frontend.addActionListener(e -> openFrontend());
        controls.add(frontend);
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) openFrontend();
            }
        });
        controls.add(openBackend);
        controls.add(originalEntry);
        JButton chain = com.github.redebug.plugin.ChainViewer.button(id -> client.chain(id), () ->
            scenarios.getSelectedItem() instanceof ScenarioItem item ? item.id() : "",
            () -> selected() == null ? null : selected().event(),
            (link,javaTarget) -> com.github.redebug.plugin.ChainViewer.locate(link,javaTarget,
                rows.stream().map(Row::event).toList(),(index,backend,call,seq) -> {
                    table.setRowSelectionInterval(index,index);
                    table.scrollRectToVisible(table.getCellRect(index,0,true));
                    if (backend) openBackend(call,seq);
                    else openFrontend();
                }));
        controls.add(mcp);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(0).setPreferredWidth(280);
        table.getColumnModel().getColumn(3).setPreferredWidth(320);
        DefaultTableCellRenderer pageRenderer = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable jtable, Object value,
                                                                     boolean selected, boolean focus, int row, int column) {
                Component component = super.getTableCellRendererComponent(jtable, value, selected, focus, row, column);
                if (row < rows.size() && rows.get(row).pageHeader()) {
                    component.setFont(component.getFont().deriveFont(Font.BOLD));
                } else if (row < rows.size() && column == 1 && !"request".equals(rows.get(row).event().has("type")
                        ? rows.get(row).event().get("type").getAsString() : "")) {
                    component.setForeground(UIManager.getColor("Label.disabledForeground"));
                }
                return component;
            }
        };
        table.setDefaultRenderer(Object.class, pageRenderer);
        table.getSelectionModel().addListSelectionListener(event -> {
            Row selected = selected();
            stack.setText(selected == null ? "" : formatStack(selected.event()));
            stack.setCaretPosition(0);
        });

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
            new JScrollPane(table), new JScrollPane(stack));
        split.setResizeWeight(0.7);
        add(controls, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(status, BorderLayout.CENTER);
        footer.add(chain, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
    }

    private void connect(ActionEvent event) {
        try {
            listVersion++;
            clearRows();
            scenarios.removeAllElements();
            sessionId = lastState = "";
            client = ScenarioClient.parse(connection.getText());
            PropertiesComponent.getInstance(project).setValue(CONNECTION, connection.getText().trim());
            status.setText("Connecting to IDEA…");
            refreshScenarios();
        } catch (RuntimeException invalid) {
            client = null;
            status.setText(invalid.getMessage());
        }
    }

    private void refreshScenarios() { refreshScenarios("", ""); }

    private void refreshScenarios(String preferred, String state) {
        if (!ensureClient()) return;
        long version = ++listVersion;
        background(client::listScenarios, () -> version == listVersion, response -> {
            List<ScenarioItem> items = new ArrayList<>();
            for (var element : response.getAsJsonArray("scenarios")) {
                JsonObject summary = element.getAsJsonObject();
                items.add(new ScenarioItem(summary.get("id").getAsString(),
                    summary.get("startedAt").getAsLong(), summary));
            }
            items.sort(Comparator.comparingLong(ScenarioItem::startedAt).reversed());
            replacingList = true;
            try {
                scenarios.removeAllElements();
                items.forEach(scenarios::addElement);
                items.stream().filter(item -> item.id().equals(preferred)).findFirst().ifPresent(scenarios::setSelectedItem);
            } finally { replacingList = false; }
            ScenarioItem item = (ScenarioItem) scenarios.getSelectedItem();
            load(item, item != null && item.id().equals(preferred) ? state : "");
            status.setText(items.isEmpty() ? "No scenarios yet. Record one from the IDEA ReDebug panel."
                : items.size() + " scenario(s).");
        });
    }

    static void updateSummary(JsonObject summary, List<JsonObject> events) {
        summary.addProperty("requests", events.stream().filter(e -> "request".equals(text(e, "type"))).count());
    }

    private void load(ScenarioItem item, String state) {
        clearRows();
        if (item == null || !ensureClient()) return;
        long version = loadVersion;
        var source = client;
        background(() -> source.loadScenario(item.id()), () -> version == loadVersion, snapshot -> {
            JsonArray events = snapshot.getAsJsonArray("events");
            List<JsonObject> sorted = new ArrayList<>();
            events.forEach(element -> sorted.add(element.getAsJsonObject()));
            updateSummary(item.summary(), sorted);
            chooser.repaint();
            sorted.sort(Comparator.comparingLong(row -> row.get("at").getAsLong()));
            String page = "";
            for (JsonObject event : sorted) {
                String type = text(event, "type");
                if ("navigation".equals(type)) {
                    page = text(event, "url").isEmpty() ? "(page load)" : text(event, "url");
                    model.addRow(new Object[]{page, "Page", "", "", "", ""});
                    rows.add(new Row(event, true, page));
                    continue;
                }
                String label = switch (type) {
                    case "click" -> "Click · " + text(event, "role");
                    case "frontendCall" -> "Frontend call";
                    case "request" -> "Request";
                    default -> type;
                };
                model.addRow(new Object[]{"", label, text(event, "method"),
                    text(event, "url") + ("click".equals(type) ? "" : " " + text(event, "role")),
                    text(event, "status"), event.has("duration") && event.get("duration").isJsonPrimitive()
                    ? Math.round(event.get("duration").getAsDouble()) : ""});
                rows.add(new Row(event, false, page));
            }
            if (follow.isSelected()) {
                if (!state.isEmpty()) lastState = state;
                String selectedId = text(snapshot, "selectedRequest");
                for (int j = 0; !selectedId.isEmpty() && j < rows.size(); j++) {
                    if (selectedId.equals(text(rows.get(j).event(), "networkEventId"))) {
                        table.setRowSelectionInterval(j, j);
                        table.scrollRectToVisible(table.getCellRect(j, 0, true));
                        break;
                    }
                }
            }
            status.setText(sorted.size() + " events · dropped " + text(snapshot, "dropped"));
        });
    }

    private void openFrontend() {
        Row row = selected();
        String base = project.getBasePath();
        if (row == null || row.pageHeader() || base == null) {
            status.setText("Select a request, frontend call or component click.");
            return;
        }
        background(() -> ScenarioSource.find(java.nio.file.Path.of(base).toRealPath(), row.event()),
            () -> selected() == row, matches -> {
                if (matches.isEmpty()) { status.setText("No matching source in this project."); return; }
                var target = matches.size() == 1 ? matches.get(0) : (ScenarioSource) JOptionPane.showInputDialog(
                    this, "Choose a frame or component", "Frontend source", JOptionPane.PLAIN_MESSAGE,
                    null, matches.toArray(), matches.get(0));
                if (target == null) return;
                var file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(target.file());
                if (file == null) { status.setText("Source is not indexed yet."); return; }
                var descriptor = new com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file, target.line(), target.column());
                var editor = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openTextEditor(descriptor, true);
                status.setText(editor == null ? "Could not open source." : target.toString());
            });
    }

    private void openBackend() { openBackend(0,0); }

    private void openBackend(long call,long seq) {
        Row selected = selected();
        if (selected == null || selected.pageHeader()) {
            status.setText("Select a request row first.");
            return;
        }
        JsonObject event = selected.event();
        String recordingId = text(event, "recordingId");
        String requestId = text(event, "debugRequestId");
        if (recordingId.isEmpty() && requestId.isEmpty()) {
            status.setText("This request has no ReDebug recording link (the backend may not have recorded it).");
            return;
        }
        if (!ensureClient()) return;
        long version = loadVersion;
        var source = client;
        boolean root = originalEntry.isSelected();
        background(() -> source.openBackend(recordingId, requestId, root && call==0,call,seq), () -> version == loadVersion, response -> {
            if (!opened(response)) {
                status.setText("IDEA: " + (response.has("error") ? text(response, "error") : "Source not opened " + text(response, "message")));
            } else {
                String where = response.has("file") ? response.get("file").getAsString()
                    + (response.has("line") && response.get("line").getAsInt() > 0
                    ? ":" + response.get("line").getAsInt() : "") : "";
                status.setText("IDEA opened " + response.get("class").getAsString()
                    + "." + response.get("method").getAsString() + (where.isEmpty() ? "" : " · " + where)
                    + " · " + response.get("message").getAsString());
            }
        });
    }

    static boolean opened(JsonObject response) {
        return !response.has("error") && response.has("opened") && response.get("opened").isJsonPrimitive()
            && response.getAsJsonPrimitive("opened").isBoolean() && response.get("opened").getAsBoolean();
    }

    private Row selected() {
        int index = table.getSelectedRow();
        return index < 0 || index >= rows.size() ? null : rows.get(index);
    }

    private boolean ensureClient() {
        if (client != null) return true;
        try {
            client = ScenarioClient.parse(connection.getText());
            return true;
        } catch (RuntimeException invalid) {
            status.setText("Connect to IDEA first: " + invalid.getMessage());
            return false;
        }
    }

    private <T> void background(java.util.concurrent.Callable<T> operation,
                            java.util.function.BooleanSupplier current, java.util.function.Consumer<T> show) {
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                T result = operation.call();
                SwingUtilities.invokeLater(() -> { if (!project.isDisposed() && current.getAsBoolean()) show.accept(result); });
            } catch (Exception failure) {
                SwingUtilities.invokeLater(() -> { if (!project.isDisposed() && current.getAsBoolean()) status.setText(failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage()); });
            }
        });
    }

    /** Formats the captured JavaScript stack of a request or frontend call event. */
    static String formatStack(JsonObject event) {
        if (event == null) return "";
        String type = text(event, "type");
        if (!"request".equals(type) && !"frontendCall".equals(type)) return "";
        if (!event.has("stack") || !event.get("stack").isJsonArray() || event.getAsJsonArray("stack").isEmpty()) {
            return "No JavaScript stack was captured for this request.";
        }
        StringBuilder text = new StringBuilder("Frontend stack");
        for (var item : event.getAsJsonArray("stack")) {
            if (!item.isJsonObject()) continue;
            JsonObject frame = item.getAsJsonObject();
            String function = text(frame, "functionName");
            text.append("\n  ");
            if ("true".equals(text(frame, "async")) && !function.startsWith("async ")) text.append("async ");
            text.append(function.isEmpty() ? "(anonymous)" : function);
            String url = text(frame, "url");
            if (url.isEmpty()) continue;
            text.append("  (").append(url);
            long line = coordinate(frame, "line");
            long column = coordinate(frame, "column");
            if (line > 0) {
                text.append(':').append(line);
                if (column > 0) text.append(':').append(column);
            }
            text.append(')');
        }
        return text.toString();
    }

    private static long coordinate(JsonObject frame, String key) {
        String value = text(frame, key);
        if (value.isEmpty()) return 0;
        try {
            return Long.parseLong(value) + 1;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }
}
