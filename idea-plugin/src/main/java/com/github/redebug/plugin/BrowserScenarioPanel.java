package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

final class BrowserScenarioPanel extends JPanel implements AutoCloseable {
    private final Supplier<Path> directory;
    private final com.intellij.ide.util.PropertiesComponent preferences;
    private static final String FRONTEND_ROOT = "redebug.browser.frontendRoot";
    private static final String WEBSTORM_LAUNCHER = "redebug.browser.webStormLauncher";
    private final JTextField connection = new JTextField(14);
    private final JLabel status = new JLabel();
    private final DefaultComboBoxModel<Path> files = new DefaultComboBoxModel<>();
    private final DefaultTableModel model = new DefaultTableModel(
        new String[]{"Time", "Event", "Method", "URL / action", "Status", "ms", "Step (by time)"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private final JTextArea stack = new JTextArea(6, 30);
    private List<JsonObject> events = List.of();
    private BrowserScenarioReceiver receiver;
    private boolean closed;

    BrowserScenarioPanel(com.intellij.openapi.project.Project project, Supplier<Path> directory, BiConsumer<String, String> openHistory) {
        super(new BorderLayout());
        this.directory = directory;
        preferences = com.intellij.ide.util.PropertiesComponent.getInstance(project);
        connection.setEditable(false);
        stack.setEditable(false);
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
            stack.setText(formatStack(row));
            stack.setCaretPosition(0);
        });
        JButton frontend = ReDebugBundle.button("browser.openVue");
        frontend.addActionListener(event -> openVue(frontend));
        JButton frontendSettings = ReDebugBundle.button("browser.vue.settings");
        frontendSettings.addActionListener(event -> configureFrontend());
        JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        controls.add(connect); controls.add(refresh); controls.add(connection);
        controls.add(chooser); controls.add(history); controls.add(frontend); controls.add(frontendSettings);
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
                for (Path file : WebStormSource.resolve(repository, source.path())) {
                    matches.putIfAbsent(file, new WebStormTarget(source.evidence(), 0, 0));
                }
                sourceMaps.resolve(repository, source.path(), source.line(), source.column()).ifPresent(location ->
                    matches.compute(location.file(), (file, previous) -> previous != null && previous.line() > 0 ? previous
                        : new WebStormTarget(source.evidence(), location.line() + 1, location.column() + 1)));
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

    private void connect() {
        try {
            if (receiver != null) receiver.close();
            receiver = new BrowserScenarioReceiver(directory.get());
            connection.setText(receiver.connection());
            connection.selectAll();
        } catch (IOException error) {
            status.setText(error.getMessage());
        }
    }

    private void refresh() {
        Path path = directory.get();
        Path selected = (Path) files.getSelectedItem();
        background(() -> {
            if (!Files.isDirectory(path)) return List.<Path>of();
            try (var entries = Files.list(path)) {
                return entries.filter(file -> file.toString().endsWith(".json")
                    && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)).sorted().limit(1000).toList();
            }
        }, list -> {
            files.removeAllElements();
            list.forEach(files::addElement);
            if (list.contains(selected)) files.setSelectedItem(selected);
        });
    }

    private void load(Path path) {
        if (path == null) return;
        long generation = ++loadGeneration;
        background(() -> {
            if (Files.size(path) > 8 * 1024 * 1024) throw new IOException("Scenario exceeds the size limit");
            return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        }, snapshot -> {
            if (generation != loadGeneration) return;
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
                model.addRow(new Object[]{Instant.ofEpochMilli(row.get("at").getAsLong()), type,
                    method, value(row, "url") + " " + value(row, "role"),
                    value(row, "status"), value(row, "duration"), step == 0 ? "" : step});
            }
            status.setText(ReDebugBundle.message("browser.dropped", value(snapshot, "dropped")));
        });
    }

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

    /**
     * FlowLayout that re-wraps on resize and reports the preferred height of the
     * wrapped layout, so controls placed in BorderLayout.NORTH are never clipped
     * by the center component.
     */
    private static final class WrapLayout extends FlowLayout {
        WrapLayout(int align, int hgap, int vgap) { super(align, hgap, vgap); }

        @Override public Dimension preferredLayoutSize(Container target) { return layoutSize(target, true); }

        @Override public Dimension minimumLayoutSize(Container target) {
            Dimension size = layoutSize(target, false);
            size.width -= getHgap() * 2;
            return size;
        }

        private Dimension layoutSize(Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                Dimension size = new Dimension(0, 0);
                int width = target.getWidth() - getHgap() * 2;
                if (width <= 0) width = Integer.MAX_VALUE;
                int rowWidth = 0, rowHeight = 0;
                for (int i = 0; i < target.getComponentCount(); i++) {
                    Component c = target.getComponent(i);
                    if (!c.isVisible()) continue;
                    Dimension d = preferred ? c.getPreferredSize() : c.getMinimumSize();
                    if (rowWidth > 0) {
                        if (rowWidth + getHgap() + d.width > width) {
                            size.width = Math.max(size.width, rowWidth);
                            size.height += rowHeight + getVgap();
                            rowWidth = 0;
                            rowHeight = 0;
                        }
                    }
                    rowWidth += (rowWidth > 0 ? getHgap() : 0) + d.width;
                    rowHeight = Math.max(rowHeight, d.height);
                }
                size.width = Math.max(size.width, rowWidth);
                size.height += rowHeight;
                Insets insets = target.getInsets();
                size.width += insets.left + insets.right + getHgap() * 2;
                size.height += insets.top + insets.bottom + getVgap() * 2;
                return size;
            }
        }
    }
}
