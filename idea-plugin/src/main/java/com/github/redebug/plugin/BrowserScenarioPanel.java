package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

final class BrowserScenarioPanel extends JPanel implements AutoCloseable {
    private final com.intellij.openapi.project.Project project;
    private final Supplier<Path> directory;
    private final com.intellij.ide.util.PropertiesComponent preferences;
    private static final String FRONTEND_ROOT = "redebug.browser.frontendRoot";
    private static final String WEBSTORM_LAUNCHER = "redebug.browser.webStormLauncher";
    private static final String PAIRING = "redebug.browser.pairing";
    private final JTextField connection = new JTextField(14);
    private final JLabel status = new JLabel();
    private final DefaultComboBoxModel<Path> files = new DefaultComboBoxModel<>();
    private final DefaultTableModel model = new DefaultTableModel(
        new String[]{"Time", "Event", "Method", "URL / action", "Status", "ms", "Step"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private static final java.time.format.DateTimeFormatter CLOCK =
        java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(java.time.ZoneId.systemDefault());
    private final JTable table = new JTable(model) {
        @Override public boolean getScrollableTracksViewportWidth() {
            return getParent() == null || getParent().getWidth() >= getMinimumSize().width;
        }
        @Override public String getToolTipText(java.awt.event.MouseEvent event) {
            int row = rowAtPoint(event.getPoint()), col = columnAtPoint(event.getPoint());
            if (row < 0 || col < 0) return null;
            if (convertColumnIndexToModel(col) == 0 && row < events.size())
                return Instant.ofEpochMilli(events.get(row).get("at").getAsLong()).toString();
            return String.valueOf(getValueAt(row, col));
        }
    };
    private final JTextArea stack = new JTextArea(6, 30);
    private List<JsonObject> events = List.of();
    private BrowserScenarioReceiver receiver;
    private boolean closed;
    private final JCheckBox follow = new JCheckBox("Follow Chrome");

    BrowserScenarioPanel(com.intellij.openapi.project.Project project, Supplier<Path> directory, BiConsumer<String, String> openHistory) {
        super(new BorderLayout());
        this.project = project;
        this.directory = directory;
        preferences = com.intellij.ide.util.PropertiesComponent.getInstance(project);
        connection.setEditable(false);
        stack.setEditable(false);
        stack.setLineWrap(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        // Keep the request summary visible at tool-window widths. The URL takes remaining space.
        table.moveColumn(3, 6);
        int[] widths = {103, 75, 62, 51, 42, 48, 170};
        for (int j = 0; j < widths.length; j++) {
            var column = table.getColumnModel().getColumn(j);
            column.setPreferredWidth(widths[j]);
            column.setMinWidth(j == 6 ? 90 : widths[j]);
        }
        table.setRowHeight(Math.max(table.getRowHeight(), table.getFontMetrics(table.getFont()).getHeight() + 4));
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing() && !closed)
                refresh();
        });
        JButton connect = ReDebugBundle.button("browser.connect");
        connect.addActionListener(event -> connect());
        JButton refresh = ReDebugBundle.button("browser.refresh");
        JComboBox<Path> chooser = new JComboBox<>(files);
        chooser.setRenderer((list, value, index, selected, focus) ->
            new DefaultListCellRenderer().getListCellRendererComponent(list,
                value == null ? "" : value.getFileName().toString(), index, selected, focus));
        chooser.addActionListener(event -> load((Path) chooser.getSelectedItem()));
        refresh.addActionListener(event -> refresh());
        JButton history = ReDebugBundle.button("browser.openHistory");
        history.addActionListener(event -> {
            JsonObject selected = selected();
            if (selected == null) return;
            String id = value(selected, "recordingId");
            String requestId = value(selected, "debugRequestId");
            if (!id.isEmpty() && events.stream().filter(row -> id.equals(value(row, "recordingId"))).count() != 1) {
                status.setText(ReDebugBundle.message("browser.history.pending"));
                return;
            }
            if (!id.isEmpty() || !requestId.isEmpty()) openHistory.accept(id, requestId);
        });
        table.getSelectionModel().addListSelectionListener(event -> {
            JsonObject row = selected();
            stack.setText(details(row));
            stack.setCaretPosition(0);
        });
        JButton frontend = ReDebugBundle.button("browser.openVue");
        frontend.addActionListener(event -> openVue(frontend));
        JButton frontendSettings = ReDebugBundle.button("browser.vue.settings");
        frontendSettings.addActionListener(event -> configureFrontend());
        JButton webstorm = ReDebugBundle.button("browser.webstorm.toggle");
        webstorm.addActionListener(event -> toggleWebstormGateway(webstorm));
        JPanel controls = new JPanel(new WrappingFlowLayout());
        controls.add(connect); controls.add(refresh); controls.add(connection);
        controls.add(chooser); controls.add(history); controls.add(frontend); controls.add(frontendSettings);
        controls.add(webstorm);
        controls.add(follow);
        controls.add(ChainViewer.button(id -> new ScenarioChain(ScenarioGatewayService.getInstance(project).session.manifests)
            .load(directory.get(), id), () -> loadedPath == null ? "" :
            loadedPath.getFileName().toString().replaceFirst("[.]json$", ""), this::selected,
            (link,javaTarget) -> ChainViewer.locate(link,javaTarget,events,(index,backend,call,seq) -> {
                table.setRowSelectionInterval(index,index);
                table.scrollRectToVisible(table.getCellRect(index,0,true));
                if (!backend) openVue(frontend);
                else if (call == 0) history.doClick();
                else ScenarioNavigator.getInstance(project).localWrite(link.recording(),value(selected(),"debugRequestId"),
                    call,seq,message -> JOptionPane.showMessageDialog(this,message));
            })));
        add(controls, BorderLayout.NORTH);
        add(new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(stack)), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
    }

    private void configureFrontend() {
        JTextField root = new JTextField(preferences.getValue(FRONTEND_ROOT, ""), 38);
        JTextField launcher = new JTextField(preferences.getValue(WEBSTORM_LAUNCHER, ""), 38);
        JPanel fields = new JPanel(new java.awt.GridLayout(0, 1));
        fields.add(ReDebugBundle.label("browser.vue.root"));
        fields.add(root);
        fields.add(ReDebugBundle.label("browser.vue.launcher"));
        fields.add(launcher);
        if (JOptionPane.showConfirmDialog(this, fields, ReDebugBundle.message("browser.vue.settings"),
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            preferences.setValue(FRONTEND_ROOT, root.getText().trim());
            preferences.setValue(WEBSTORM_LAUNCHER, launcher.getText().trim());
        }
    }

    private record WebStormTarget(String evidence, long line, long column) {}

    private void openInWebStorm(JButton anchor, JsonObject selected, java.util.Set<VueSource> sources, Path root) {
        String launcher = preferences.getValue(WEBSTORM_LAUNCHER, "");
        background(() -> {
            var matches = new java.util.LinkedHashMap<Path, WebStormTarget>();
            Path repository = root.toRealPath();
            BrowserSourceMap sourceMaps = new BrowserSourceMap();
            for (VueSource source : sources) {
                var mapped = sourceMaps.resolve(repository, source.path(), source.line(), source.column());
                if (mapped.isPresent()) {
                    var location = mapped.get();
                    matches.putIfAbsent(location.file(), new WebStormTarget(source.evidence(), location.line() + 1, location.column() + 1));
                } else {
                    for (Path file : WebStormSource.resolve(repository, source.path()))
                        matches.putIfAbsent(file, new WebStormTarget(source.evidence(), source.line() + 1, source.column() + 1));
                }
            }
            return matches;
        }, matches -> {
            if (selected() != selected || !anchor.isShowing()) return;
            if (matches.isEmpty()) {
                status.setText(ReDebugBundle.message("browser.vue.externalUnavailable"));
                return;
            }
            JPopupMenu menu = new JPopupMenu();
            matches.forEach((file, target) -> {
                String coordinates = target.line() > 0 ? ":" + target.line() + ":" + target.column() : "";
                JMenuItem item = new JMenuItem(target.evidence() + " · WebStorm · " + file + coordinates);
                item.addActionListener(event -> background(() -> {
                    WebStormSource.open(file, launcher, target.line(), target.column());
                    return null;
                }, ignored -> {}));
                menu.add(item);
            });
            menu.show(anchor, 0, anchor.getHeight());
        });
    }

    private record VueSource(String path, String evidence, long line, long column) {}

    private void openVue(JButton anchor) {
        JsonObject row = selected();
        if (row == null) return;
        var sources = new java.util.LinkedHashSet<VueSource>();
        collectVueSources(row, "stack", "frontendCall".equals(value(row, "type"))
            ? "browser.stack.frontendCall" : "browser.vue.initiator", sources);
        if ("click".equals(value(row, "type"))) {
            collectVueSources(row, "components", "browser.vue.clicked", sources);
        } else if ("request".equals(value(row, "type")) || "frontendCall".equals(value(row, "type"))) {
            for (int index = table.getSelectedRow() - 1; index >= 0; index--) {
                JsonObject previous = events.get(index);
                if ("navigation".equals(value(previous, "type"))) break;
                if ("click".equals(value(previous, "type"))) {
                    collectVueSources(previous, "components", "browser.vue.nearby", sources);
                    break;
                }
            }
        }
        String root = preferences.getValue(FRONTEND_ROOT, "");
        if (!root.isBlank()) {
            try {
                openInWebStorm(anchor, row, sources, Path.of(root));
            } catch (java.nio.file.InvalidPathException invalid) {
                status.setText(ReDebugBundle.message("browser.vue.externalUnavailable"));
            }
            return;
        }
        background(() -> com.intellij.openapi.application.ReadAction.compute(() ->
            sources.stream().flatMap(source -> BrowserSourceResolver.resolve(source.path(), source.evidence()).stream())
                .distinct().toList()), locations -> {
            if (selected() != row) return;
            if (locations.isEmpty()) {
                status.setText(ReDebugBundle.message("browser.vue.unavailable"));
                return;
            }
            JPopupMenu menu = new JPopupMenu();
            for (BrowserSourceResolver.Location location : locations) {
                JMenuItem item = new JMenuItem(location.toString());
                item.addActionListener(event -> {
                    if (!location.project().isDisposed() && location.file().isValid()) {
                        new com.intellij.openapi.fileEditor.OpenFileDescriptor(location.project(), location.file()).navigate(true);
                    }
                });
                menu.add(item);
            }
            menu.show(anchor, 0, anchor.getHeight());
        });
    }

    private static void collectVueSources(JsonObject row, String field, String key, java.util.Set<VueSource> sources) {
        if (!row.has(field) || !row.get(field).isJsonArray()) return;
        for (var frame : row.getAsJsonArray(field)) {
            if (frame.isJsonObject()) {
                JsonObject location = frame.getAsJsonObject();
                String path = value(location, "url");
                long line = displayCoordinate(location, "line") - 1;
                long column = displayCoordinate(location, "column") - 1;
                if (!BrowserSourceResolver.sourcePath(path).isEmpty() || (field.equals("stack") && line >= 0 && column >= 0)) {
                    sources.add(new VueSource(path, ReDebugBundle.message(key), line, column));
                }
            }
        }
    }

    /** Starts or stops the local gateway that serves scenarios to the WebStorm plugin. */
    private void toggleWebstormGateway(JButton webstorm) {
        ScenarioGatewayService service = ScenarioGatewayService.getInstance(project);
        if (service.running()) {
            service.stop();
            connection.setText(receiver == null ? "" : receiver.connection());
            status.setText(ReDebugBundle.message("browser.webstorm.stopped"));
        } else {
            try {
                String connectionValue = service.start();
                connection.setText(connectionValue);
                connection.selectAll();
                status.setText(ReDebugBundle.message("browser.webstorm.started", connectionValue));
            } catch (IOException error) {
                status.setText(error.getMessage());
            }
        }
    }

    private void connect() {
        try {
            if (receiver != null) receiver.close();
            String[] previous = preferences.getValue(PAIRING, "").split(":");
            int port = previous.length == 2 && previous[0].matches("\\d{1,5}") ? Integer.parseInt(previous[0]) : 0;
            String token = previous.length == 2 && previous[1].matches("[a-f0-9]{64}") ? previous[1] : null;
            receiver = new BrowserScenarioReceiver(directory.get(), port, token, this::scenarioReceived,
                ScenarioGatewayService.getInstance(project).session);
            preferences.setValue(PAIRING, receiver.connection());
            connection.setText(receiver.connection());
            connection.selectAll();
        } catch (IOException error) {
            status.setText(error.getMessage());
        }
    }

    /** Invoked on the receiver's server thread after a scenario snapshot is written. */
    private void scenarioReceived(Path file) {
        SwingUtilities.invokeLater(() -> {
            if (closed || !file.getParent().equals(directory.get().toAbsolutePath().normalize())) return;
            if (files.getIndexOf(file) < 0) refresh(follow.isSelected() ? file : null);
            if (follow.isSelected() && files.getIndexOf(file) >= 0 && !file.equals(files.getSelectedItem()))
                files.setSelectedItem(file);
            else if (file.equals(files.getSelectedItem())) load(file);
        });
    }

    void directoryChanged() {
        ScenarioGatewayService.getInstance(project).session.bind(directory.get());
        files.removeAllElements();
        load(null);
        stack.setText("");
        status.setText(" ");
        refresh();
    }

    private final ScenarioIndex index = new ScenarioIndex();
    private long refreshGeneration;
    private void refresh() { refresh(null); }
    private void refresh(Path preferred) {
        long generation = ++refreshGeneration;
        Path path = directory.get().toAbsolutePath().normalize();

        background(() -> index.latest(path, 1000).stream()
            .map(item -> path.resolve(item.get("id").getAsString() + ".json")).toList(), list -> {
            if (generation != refreshGeneration) return;
            Path selected = preferred != null ? preferred : (Path) files.getSelectedItem();
            if (list.size() == files.getSize() && java.util.stream.IntStream.range(0, files.getSize())
                    .allMatch(j -> list.get(j).equals(files.getElementAt(j)))) {
                if (selected != null && !selected.equals(files.getSelectedItem()) && list.contains(selected))
                    files.setSelectedItem(selected);
                else load((Path) files.getSelectedItem());
                return;
            }
            files.removeAllElements();
            list.forEach(files::addElement);
            if (list.contains(selected)) files.setSelectedItem(selected);
        });
    }

    private void load(Path path) {
        long generation = ++loadGeneration;
        if (path == null || !path.equals(loadedPath)) {
            loadedPath = null;
            loadedRevision = -1;
            events = List.of();
            model.setRowCount(0);
        }
        if (path == null) return;
        background(() -> {
            if (Files.size(path) > 8 * 1024 * 1024) throw new IOException("Scenario exceeds the size limit");
            return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        }, snapshot -> {
            if (generation != loadGeneration) return;
            long revision = snapshot.has("revision") ? snapshot.get("revision").getAsLong() : 0;
            if (path.equals(loadedPath) && revision <= loadedRevision) return;
            JsonObject previous = selected();
            var visible = table.getVisibleRect();
            loadedPath = path;
            loadedRevision = revision;
            var rows = new java.util.ArrayList<JsonObject>();
            snapshot.getAsJsonArray("events").forEach(item -> rows.add(item.getAsJsonObject()));
            rows.sort(Comparator.comparingLong(row -> row.get("at").getAsLong()));
            events = rows;
            model.setRowCount(0);
            int step = 0;
            for (JsonObject row : rows) {
                String type = value(row, "type");
                if ("click".equals(type) || "navigation".equals(type)) step++;
                String method = value(row, "method");
                if ("frontendCall".equals(type)) {
                    type = ReDebugBundle.message("browser.stack.frontendCall");
                    String transport = value(row, "transport");
                    method = method.isEmpty() ? transport : transport + " · " + method;
                }
                model.addRow(new Object[]{CLOCK.format(Instant.ofEpochMilli(row.get("at").getAsLong())), type,
                    method, value(row, "url") + " " + value(row, "role"),
                    value(row, "status"), value(row, "duration"), step == 0 ? "" : step});
            }
            int index = previous == null ? -1 : rows.indexOf(previous);
            if (follow.isSelected() && !value(snapshot, "selectedRequest").isEmpty()) {
                for (int j = 0; j < rows.size(); j++)
                    if (value(snapshot, "selectedRequest").equals(value(rows.get(j), "networkEventId"))) index = j;
            }
            if (index >= 0) table.setRowSelectionInterval(index, index);
            if (follow.isSelected() && index >= 0) table.scrollRectToVisible(table.getCellRect(index, 0, true));
            else if (previous != null) table.scrollRectToVisible(visible);
            status.setText(ReDebugBundle.message("browser.dropped", value(snapshot, "dropped")));
        });
    }

    private Path loadedPath;
    private long loadedRevision = -1;
    private long loadGeneration;

    private <T> void background(java.util.concurrent.Callable<T> operation, java.util.function.Consumer<T> show) {
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                T result = operation.call();
                SwingUtilities.invokeLater(() -> { if (!closed) show.accept(result); });
            } catch (Exception error) {
                SwingUtilities.invokeLater(() -> { if (!closed) status.setText(error.getMessage()); });
            }
        });
    }

    private JsonObject selected() {
        int index = table.getSelectedRow();
        return index < 0 || index >= events.size() ? null : events.get(index);
    }

    static String details(JsonObject row) {
        if (row == null) return "";
        String time = Instant.ofEpochMilli(row.get("at").getAsLong()).toString();
        String summary = (time + "  " + value(row, "method") + " " + value(row, "status")
            + "\n" + value(row, "url")).strip();
        String frames = formatStack(row);
        return frames.isEmpty() ? summary : summary + "\n" + frames;
    }

    static String formatStack(JsonObject row) {
        if (row == null) return "";
        boolean frontendCall = "frontendCall".equals(value(row, "type"));
        if (!frontendCall && !"request".equals(value(row, "type"))) return "";
        if (!row.has("stack") || !row.get("stack").isJsonArray() || row.getAsJsonArray("stack").isEmpty()) {
            return ReDebugBundle.message("browser.stack.unavailable");
        }
        StringBuilder text = new StringBuilder(ReDebugBundle.message(frontendCall
            ? "browser.stack.frontendCall" : "browser.vue.initiator"));
        for (var item : row.getAsJsonArray("stack")) {
            if (!item.isJsonObject()) continue;
            JsonObject frame = item.getAsJsonObject();
            String function = value(frame, "functionName");
            if ("true".equals(value(frame, "async")) && !function.startsWith("async ")) text.append("\n  async ");
            else text.append("\n  ");
            text.append(function.isEmpty() ? ReDebugBundle.message("browser.stack.anonymous") : function);
            String url = value(frame, "url");
            if (url.isEmpty()) continue;
            text.append("  (").append(url);
            long line = displayCoordinate(frame, "line");
            long column = displayCoordinate(frame, "column");
            if (line > 0) {
                text.append(':').append(line);
                if (column > 0) text.append(':').append(column);
            }
            text.append(')');
        }
        return text.toString();
    }

    private static long displayCoordinate(JsonObject frame, String key) {
        String value = value(frame, key);
        if (value.isEmpty()) return 0;
        try {
            return Long.parseLong(value) + 1;
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static String value(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    @Override public void close() {
        closed = true;
        if (receiver != null) receiver.close();
    }
}
