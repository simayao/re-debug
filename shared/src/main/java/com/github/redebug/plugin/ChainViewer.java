package com.github.redebug.plugin;

import com.google.gson.*;
import javax.swing.*;
import javax.swing.tree.*;
import java.awt.Dimension;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

/** Local report only. No database connection or source file access. */
public final class ChainViewer {
    private ChainViewer() {}
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        .withZone(ZoneId.systemDefault());

    @FunctionalInterface public interface Loader { JsonObject load(String id) throws Exception; }
    @FunctionalInterface public interface Jump { void open(int index, boolean java, long call, long sequence); }
    public record Link(String network, String recording, long call, long sequence) {}
    public static void locate(Link link, boolean java, java.util.List<JsonObject> events, Jump jump) {
        int found = -1;
        for (int i=0; i<events.size(); i++) {
            var e = events.get(i);
            if (!"request".equals(str(e,"type")) || !link.network().equals(str(e,"networkEventId"))) continue;
            if (found >= 0 || !link.recording().equals(str(e,"recordingId"))) return;
            found = i;
        }
        if (found >= 0 && !link.network().isBlank()) jump.open(found,java,link.call(),link.sequence());
    }
    public static JButton button(Loader loader, Supplier<String> scenario, Supplier<JsonObject> selected,
                                 java.util.function.BiConsumer<Link,Boolean> navigate) {
        JButton button = new JButton("四端链路…");
        button.setToolTipText("按场景自动关联。按住 Shift 点击可导入本地 JSON");
        button.addActionListener(e -> {
            String expected = scenario.get();
            JsonObject row = selected.get();
            Path manual;
            if (expected.isBlank() || (e.getModifiers() & java.awt.event.ActionEvent.SHIFT_MASK) != 0) {
                JFileChooser picker = new JFileChooser();
                picker.setFileHidingEnabled(false);
                if (picker.showOpenDialog(button) != JFileChooser.APPROVE_OPTION) return;
                manual = picker.getSelectedFile().toPath();
            } else manual = null;
            button.setEnabled(false);
            new SwingWorker<View, Void>() {
                protected View doInBackground() throws Exception {
                    if (manual == null) return build(loader.load(expected),expected,row);
                    Path path = manual;
                    if (!Files.isRegularFile(path) || Files.size(path) > 16 * 1024 * 1024)
                        throw new IllegalArgumentException();
                    return build(JsonParser.parseString(Files.readString(path)).getAsJsonObject(), expected, row);
                }
                protected void done() {
                    button.setEnabled(true);
                    if (!button.isShowing() || !expected.equals(scenario.get())) return;
                    View view;
                    try { view = get(); }
                    catch (Exception failure) {
                        JOptionPane.showMessageDialog(button, "无法加载，请核对场景、录制文件及 IDEA 网关版本。Shift 点击可导入 16 MiB 以内的报告。");
                        return;
                    }
                    JTree tree = new JTree(view.root());
                    tree.setCellRenderer(new DefaultTreeCellRenderer() {
                        @Override public void setText(String label) {
                            super.setText(label == null ? "" : label.replace('<', '＜'));
                        }
                    });
                    TreePath focus = new TreePath(view.focus().getPath());
                    tree.expandPath(focus);
                    tree.setSelectionPath(focus);
                    JScrollPane scroll = new JScrollPane(tree);
                    scroll.setPreferredSize(new Dimension(860, 500));
                    SwingUtilities.invokeLater(() -> tree.scrollPathToVisible(focus));
                    JButton backend = new JButton("定位 Java");
                    JButton frontend = new JButton("定位 Vue");
                    JPanel panel = new JPanel(new java.awt.BorderLayout());
                    panel.add(scroll);
                    JPanel actions = new JPanel();
                    actions.add(new JLabel("选择请求或变动字段，跳转到关联源码"));
                    actions.add(backend);
                    actions.add(frontend);
                    panel.add(actions, java.awt.BorderLayout.SOUTH);
                    Runnable update = () -> {
                        Link link = view.link(tree.getSelectionPath());
                        boolean active = manual == null && link != null && !link.network().isBlank();
                        frontend.setEnabled(active);
                        backend.setEnabled(active && !link.recording().isBlank());
                        backend.setText(active && link.call()>0 ? "定位 Java 写入帧" : "定位 Java 入口");
                    };
                    tree.addTreeSelectionListener(change -> update.run());
                    update.run();
                    var dialog = new JOptionPane(panel,JOptionPane.PLAIN_MESSAGE).createDialog(button,"四端链路 · 点击按时间关联，仅供定位");
                    for (JButton action : List.of(backend,frontend)) action.addActionListener(evt -> {
                        var link = view.link(tree.getSelectionPath());
                        dialog.dispose();
                        if (link != null && expected.equals(scenario.get())) navigate.accept(link,action == backend);
                    });
                    dialog.setVisible(true);
                    dialog.dispose();
                }
            }.execute();
        });
        return button;
    }

    record View(DefaultMutableTreeNode root, DefaultMutableTreeNode focus, Map<DefaultMutableTreeNode,Link> links) {
        Link link(TreePath path) {
            for (;path != null;path=path.getParentPath()) {
                var value = links.get(path.getLastPathComponent());
                if (value != null) return value;
            }
            return null;
        }
    }
    private static String str(JsonObject o, String k) {
        return o == null || !o.has(k) || o.get(k).isJsonNull() ? "" : o.get(k).getAsString();
    }
    private static JsonArray array(JsonObject o, String k) {
        return o.has(k) ? o.getAsJsonArray(k) : new JsonArray();
    }
    private static DefaultMutableTreeNode add(DefaultMutableTreeNode parent, String label) {
        var child = new DefaultMutableTreeNode(label);
        parent.add(child);
        return child;
    }
    private static String time(JsonObject o) {
        return TIME.format(Instant.ofEpochMilli(o.get("at").getAsLong()));
    }
    static View build(JsonObject report, String expected, JsonObject selected) {
        String id = str(report,"scenarioId");
        if (id.isBlank() || (!expected.isBlank() && !expected.equals(id))) throw new IllegalArgumentException();
        var clicks = report.getAsJsonArray("clicks");
        var requests = report.getAsJsonArray("requests");
        var changes = report.getAsJsonArray("changes");
        var root = new DefaultMutableTreeNode(str(report,"state") + " · " + clicks.size() + " 次点击 · "
            + requests.size() + " 请求 · " + changes.size() + " 行变动 · " + id);
        var links = new IdentityHashMap<DefaultMutableTreeNode,Link>();
        var actions = new HashMap<String,DefaultMutableTreeNode>();
        DefaultMutableTreeNode focus = null, save = null;
        int index = 0;
        for (var item : clicks) {
            var c = item.getAsJsonObject();
            String key = str(c,"actionId");
            var node = add(root, ++index + "  " + time(c) + "  " + str(c,"role") + "  " + array(c,"components"));
            if (key.isBlank() || actions.put(key,node) != null) throw new IllegalArgumentException();
            if (key.equals(str(selected,"actionId"))) focus = node;
        }
        var other = add(root, "未关联点击的请求");
        for (var item : requests) {
            var r = item.getAsJsonObject();
            String url = str(r,"url");
            var node = add(actions.getOrDefault(str(r,"precedingAction"),other),
                time(r) + "  " + str(r,"method") + " " + url + "  [" + str(r,"status") + "]");
            if (!str(r,"networkEventId").isBlank() && str(r,"networkEventId").equals(str(selected,"networkEventId"))) focus = node;
            if (!str(report,"writeEventId").isBlank() && str(report,"writeEventId").equals(str(r,"networkEventId"))) save = node;
            links.put(node,new Link(str(r,"networkEventId"),str(r,"recordingId"),0,0));
            var stack = array(r,"stack");
            if (!stack.isEmpty()) {
                var frames = add(node,"前端调用栈");
                for (var frame : stack) {
                    var f = frame.getAsJsonObject();
                    add(frames,str(f,"functionName") + "  " + str(f,"file") + ":" + str(f,"line") + ":" + str(f,"column"));
                }
            }
            if (r.has("backend") && !r.get("backend").isJsonNull()) backend(node,r.getAsJsonObject("backend"));
        }
        if (!changes.isEmpty()) {
            var db = add(save == null ? root : save,"Binlog · " + changes.size() + " 行");
            for (var item : changes) {
                var c = item.getAsJsonObject();
                var j = c.getAsJsonObject("jdbc");
                var row = add(db, str(c,"action") + " " + str(c,"database") + "." + str(c,"table") +
                    "  " + str(c,"binlogFile") + ":" + str(c,"offset") +
                    (j == null ? "  无唯一 JDBC 匹配" : "  JDBC #" + str(j,"sequence") + "  call #" + str(j,"callId")));
                Link parent = links.get(save);
                if (parent != null && j == null) links.put(row,new Link("","",0,0));
                if (parent != null && j != null && j.has("callId") && j.has("sequence")) {
                    links.put(row,new Link(parent.network(),parent.recording(),j.get("callId").getAsLong(),j.get("sequence").getAsLong()));
                }
                for (var field : array(c,"fields")) {
                    String key = field.getAsString();
                    String delta = str(c.getAsJsonObject("diff"),key);
                    add(row,key + (delta.isEmpty() ? "" : "    " + delta));
                }
            }
        }
        return new View(root,focus != null ? focus : save != null ? save : root,links);
    }

    private static void backend(DefaultMutableTreeNode node, JsonObject b) {
        var java = add(node,"Java  " + str(b,"id") + (Boolean.parseBoolean(str(b,"truncated")) ? "  已截断" : ""));
        var calls = new HashMap<String,DefaultMutableTreeNode>();
        for (var item : array(b,"calls")) {
            var c = item.getAsJsonObject();
            String id = str(c,"callId");
            var parent = calls.getOrDefault(str(c,"parentCallId"),java);
            calls.put(id,add(parent,"#" + id + "  " + str(c,"className") + "." + str(c,"methodName")));
        }
        if (calls.isEmpty()) for (var method : array(b,"methods")) add(java,method.getAsString());
        if (array(b,"writes").isEmpty()) return;
        var sql = add(node,"JDBC 写操作 · " + array(b,"writes").size());
        for (var item : array(b,"writes")) {
            var w = item.getAsJsonObject();
            String call = str(w,"callId");
            String label = "#" + str(w,"sequence") + "  " + str(w,"action") + " " + str(w,"table")
                + "  call #" + call + "  snapshot #" + str(w,"snapshotId");
            add(sql,label);
            if (calls.containsKey(call)) add(calls.get(call),label);
        }
    }
}
