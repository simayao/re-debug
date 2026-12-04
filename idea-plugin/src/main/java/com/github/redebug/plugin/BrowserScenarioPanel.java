package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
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
    private final JTextField connection = new JTextField(30);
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

    BrowserScenarioPanel(Supplier<Path> directory, BiConsumer<String, String> openHistory) {
        super(new BorderLayout());
        this.directory = directory;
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
            stack.setText(row != null && row.has("stack") ? row.get("stack").toString() : "");
        });
        JButton frontend = ReDebugBundle.button("browser.openVue");
        frontend.addActionListener(event -> openVue(frontend));
        JPanel controls = new JPanel();
        controls.add(connect); controls.add(connection); controls.add(refresh);
        controls.add(chooser); controls.add(history); controls.add(frontend);
        add(controls, BorderLayout.NORTH);
        add(new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(stack)), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
    }

    private record VueSource(String path, String evidence) {}

    private void openVue(JButton anchor) {
        JsonObject row = selected();
        if (row == null) return;
        var sources = new java.util.LinkedHashSet<VueSource>();
        collectVueSources(row, "stack", "browser.vue.initiator", sources);
        if ("click".equals(value(row, "type"))) {
            collectVueSources(row, "components", "browser.vue.clicked", sources);
        } else if ("request".equals(value(row, "type"))) {
            for (int index = table.getSelectedRow() - 1; index >= 0; index--) {
                JsonObject previous = events.get(index);
                if ("navigation".equals(value(previous, "type"))) break;
                if ("click".equals(value(previous, "type"))) {
                    collectVueSources(previous, "components", "browser.vue.nearby", sources);
                    break;
                }
            }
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
                String path = value(frame.getAsJsonObject(), "url");
                if (!BrowserSourceResolver.sourcePath(path).isEmpty()) {
                    sources.add(new VueSource(path, ReDebugBundle.message(key)));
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
                model.addRow(new Object[]{Instant.ofEpochMilli(row.get("at").getAsLong()), value(row, "type"),
                    value(row, "method"), value(row, "url") + " " + value(row, "role"),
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

    private static String value(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    @Override public void close() {
        closed = true;
        if (receiver != null) receiver.close();
    }
}
