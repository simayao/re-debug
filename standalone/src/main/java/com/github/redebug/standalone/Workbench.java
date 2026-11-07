package com.github.redebug.standalone;

import com.google.gson.GsonBuilder;
import com.github.redebug.plugin.StandaloneHistory;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.Callable;

/** First independent workbench: it uses the same Agent protocol and recording files as the plugin. */
public final class Workbench {
    private final JFrame frame = new JFrame("ReDebug · 独立工作台");
    private final DefaultListModel<LocalTargets.Target> targets = new DefaultListModel<>();
    private final JList<LocalTargets.Target> targetList = new JList<>(targets);
    private final DefaultListModel<JavaProcesses.ProcessInfo> jvms = new DefaultListModel<>();
    private final JList<JavaProcesses.ProcessInfo> jvmList = new JList<>(jvms);
    private final DefaultListModel<Path> recordings = new DefaultListModel<>();
    private final JList<Path> recordingList = new JList<>(recordings);
    private final JTextField directory = new JTextField(Path.of(System.getProperty("user.home"), ".redebug", "recordings").toString());
    private final JPasswordField token = new JPasswordField();
    private final JTextField filterMethod = new JTextField();
    private final JTextField filterPath = new JTextField();
    private final JTextField filterHeader = new JTextField();
    private final JTextField filterValue = new JTextField();
    private final JTextArea details = new JTextArea();
    private final JLabel message = new JLabel("选择录制目录，发现本地 Agent。");
    private final JLabel metrics = new JLabel("选择进程以监控 JVM。");
    private final java.util.concurrent.atomic.AtomicBoolean polling = new java.util.concurrent.atomic.AtomicBoolean();
    private final AgentClient agent = new AgentClient();
    private SshTunnel remoteTunnel;
    private LocalTargets.Target remoteTarget;

    public static void main(String[] args) { SwingUtilities.invokeLater(() -> new Workbench().show()); }

    private void show() {
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent event) { if (remoteTunnel != null) remoteTunnel.close(); }
        });
        frame.setMinimumSize(new Dimension(900, 600));
        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBorder(new EmptyBorder(16, 16, 16, 16));
        JLabel title = new JLabel("ReDebug  /  调试工作台");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 22f));
        JPanel top = new JPanel(new BorderLayout(8, 8));
        top.add(title, BorderLayout.NORTH);
        JPanel settings = new JPanel(new GridLayout(3, 4, 8, 8));
        settings.add(new JLabel("录制目录")); settings.add(directory);
        settings.add(new JLabel("Agent token")); settings.add(token);
        settings.add(new JLabel("请求方法")); settings.add(filterMethod);
        settings.add(new JLabel("精确路径")); settings.add(filterPath);
        settings.add(new JLabel("匹配请求头")); settings.add(filterHeader);
        settings.add(new JLabel("请求头值")); settings.add(filterValue);
        top.add(settings, BorderLayout.CENTER); root.add(top, BorderLayout.NORTH);
        targetList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        recordingList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        recordingList.addListSelectionListener(event -> { if (!event.getValueIsAdjusting() && recordingList.getSelectedValue() != null) openRecording(recordingList.getSelectedValue()); });
        JTabbedPane navigation = new JTabbedPane();
        navigation.add("已注册 Agent", new JScrollPane(targetList));
        navigation.add("本地 JVM", new JScrollPane(jvmList));
        navigation.add("历史录制", new JScrollPane(recordingList));
        details.setEditable(false); details.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, navigation, new JScrollPane(details));
        split.setResizeWeight(.3); root.add(split, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(8, 8));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        button(actions, "刷新", this::refresh);
        button(actions, "发现远程", this::discoverRemote);
        button(actions, "SSH 连接", this::connectRemote);
        button(actions, "断开 SSH", this::disconnectRemote);
        button(actions, "快照探针", this::installProbe);
        button(actions, "清除探针", () -> command("snapshot-probe-clear"));
        button(actions, "下载录制", this::downloadRecordings);
        button(actions, "浏览历史", this::browseHistory);
        button(actions, "状态", () -> command("status"));
        button(actions, "录制下个请求", () -> command("arm"));
        button(actions, "开始连续录制", () -> command("start"));
        button(actions, "停止录制", () -> command("disarm"));
        bottom.add(actions, BorderLayout.NORTH);
        JPanel statusBar = new JPanel(new GridLayout(2, 1)); statusBar.add(metrics); statusBar.add(message);
        bottom.add(statusBar, BorderLayout.SOUTH); root.add(bottom, BorderLayout.SOUTH);
        frame.setContentPane(root); frame.setSize(1100, 720); frame.setLocationRelativeTo(null); frame.setVisible(true);
        refresh();
        targetList.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) pollMetrics(); });
        new javax.swing.Timer(5000, event -> pollMetrics()).start();
    }

    private static void button(JPanel panel, String text, Runnable action) {
        JButton button = new JButton(text); button.addActionListener(event -> action.run()); panel.add(button);
    }

    private void refresh() {
        Path path = Path.of(directory.getText()).toAbsolutePath().normalize();
        runAsync("正在发现进程和录制…", () -> {
            var found = LocalTargets.discover(path);
            var processes = JavaProcesses.discover(found);
            java.util.List<Path> history;
            if (!Files.isDirectory(path)) history = java.util.List.of();
            else try (var paths = Files.list(path)) {
                history = paths.filter(p -> !p.getFileName().toString().startsWith(".")).filter(Files::isDirectory).filter(p -> Files.isRegularFile(p.resolve("recording.json")) || Files.isRegularFile(p.resolve("metadata.properties")))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).limit(1000).toList();
            }
            SwingUtilities.invokeLater(() -> { targets.clear(); found.forEach(targets::addElement); jvms.clear(); processes.forEach(jvms::addElement); if (remoteTarget != null && remoteTunnel != null && remoteTunnel.isAlive()) targets.addElement(remoteTarget); recordings.clear(); history.forEach(recordings::addElement); });
            return "找到 " + processes.size() + " 个 Java 进程，" + found.size() + " 个 Agent，" + history.size() + " 条录制。";
        });
    }

    private void pollMetrics() {
        LocalTargets.Target target = targetList.getSelectedValue();
        if (target == null) { metrics.setText("选择进程以监控 JVM。"); return; }
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { metrics.setText("输入 Agent token 后开始监控。"); return; }
        if (!polling.compareAndSet(false, true)) return;
        new SwingWorker<com.google.gson.JsonObject, Void>() {
            @Override protected com.google.gson.JsonObject doInBackground() throws Exception { return agent.send(target, secret, "status"); }
            @Override protected void done() {
                polling.set(false);
                if (!target.equals(targetList.getSelectedValue())) return;
                try {
                    var status = get();
                    if (!status.has("jvmMetrics") || !status.get("jvmMetrics").isJsonObject()) { metrics.setText("当前 Agent 未提供 JVM 指标；重启并加载新版本可启用。"); return; }
                    var m = status.getAsJsonObject("jvmMetrics");
                    metrics.setText("堆 " + mib(m, "heapUsedBytes") + " / " + mib(m, "heapMaxBytes") + " MiB   ·   线程 " + metric(m, "threadCount")
                        + "   ·   GC 次数 " + metric(m, "gcCount") + "   ·   GC 时间 " + metric(m, "gcTimeMillis") + " ms   ·   进程 CPU 累计 " + cpuSeconds(m));
                } catch (Exception error) { metrics.setText("JVM 监控暂不可用，请检查连接和 token。"); }
            }
        }.execute();
    }
    private static String metric(com.google.gson.JsonObject value, String name) {
        return value.has(name) && !value.get(name).isJsonNull() ? value.get(name).getAsString() : "不可用";
    }
    private static String mib(com.google.gson.JsonObject value, String name) {
        return value.has(name) && !value.get(name).isJsonNull() ? String.format(java.util.Locale.ROOT, "%.1f", value.get(name).getAsDouble() / 1048576d) : "不可用";
    }
    private static String cpuSeconds(com.google.gson.JsonObject value) {
        return value.has("processCpuTimeNanos") && !value.get("processCpuTimeNanos").isJsonNull() ? String.format(java.util.Locale.ROOT, "%.1f s", value.get("processCpuTimeNanos").getAsDouble() / 1e9) : "不可用";
    }

    private void connectRemote() {
        JTextField host = new JTextField(); JTextField sshPort = new JTextField("22"); JTextField agentPort = new JTextField("63343");
        JPanel form = new JPanel(new GridLayout(3, 2, 8, 8));
        form.add(new JLabel("SSH 地址（user@host）")); form.add(host);
        form.add(new JLabel("SSH 端口")); form.add(sshPort);
        form.add(new JLabel("远程 Agent 端口")); form.add(agentPort);
        if (JOptionPane.showConfirmDialog(frame, form, "连接远程 Agent", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { message.setText("请先输入远程 Agent token。"); return; }
        final int ssh, remote;
        try { ssh = Integer.parseInt(sshPort.getText()); remote = Integer.parseInt(agentPort.getText()); }
        catch (NumberFormatException error) { message.setText("端口必须是数字。"); return; }
        String destination = host.getText().trim();
        openRemote(destination, ssh, remote, "", secret);
    }

    private void openRemote(String destination, int ssh, int remote, String expectedInstance, String secret) {
        message.setText("正在建立 SSH 连接…");
        new SwingWorker<java.util.Map.Entry<SshTunnel, LocalTargets.Target>, Void>() {
            @Override protected java.util.Map.Entry<SshTunnel, LocalTargets.Target> doInBackground() throws Exception {
                SshTunnel tunnel = SshTunnel.connect(destination, ssh, remote);
                try {
                    LocalTargets.Target temporary = new LocalTargets.Target(0, tunnel.port(), expectedInstance, destination, "");
                    var status = agent.send(temporary, secret, "status");
                    if (!tunnel.isAlive()) throw new java.io.IOException("SSH 连接已关闭");
                    long pid = status.has("processId") ? Long.parseLong(status.get("processId").getAsString()) : 0;
                    String service = status.has("serviceName") ? status.get("serviceName").getAsString() : "Java application";
                    return java.util.Map.entry(tunnel, new LocalTargets.Target(pid, tunnel.port(), status.get("instanceId").getAsString(), service + " @ " + destination, ""));
                } catch (Exception error) { tunnel.close(); throw error; }
            }
            @Override protected void done() {
                try {
                    var connection = get(); disconnectRemote(); remoteTunnel = connection.getKey(); remoteTarget = connection.getValue();
                    targets.addElement(remoteTarget); targetList.setSelectedValue(remoteTarget, true); message.setText("SSH 已连接：" + remoteTarget.name());
                } catch (Exception error) { Throwable cause = error.getCause() == null ? error : error.getCause(); message.setText("SSH 连接失败：" + cause.getMessage()); }
            }
        }.execute();
    }

    private void discoverRemote() {
        JTextField host = new JTextField(); JTextField port = new JTextField("22"); JTextField directory = new JTextField("~/.redebug/recordings");
        JPanel form = new JPanel(new GridLayout(3, 2, 8, 8));
        form.add(new JLabel("SSH 地址（user@host）")); form.add(host); form.add(new JLabel("SSH 端口")); form.add(port);
        form.add(new JLabel("远程录制目录")); form.add(directory);
        if (JOptionPane.showConfirmDialog(frame, form, "发现远程 Agent", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { message.setText("请先输入远程 Agent token。"); return; }
        final int ssh;
        try { ssh = Integer.parseInt(port.getText().trim()); }
        catch (NumberFormatException invalid) { message.setText("SSH 端口必须是数字。"); return; }
        String destination = host.getText().trim(), remoteDirectory = directory.getText().trim();
        message.setText("正在发现远程 Agent…");
        new SwingWorker<java.util.List<RemoteDiscovery.RemoteAgent>, Void>() {
            @Override protected java.util.List<RemoteDiscovery.RemoteAgent> doInBackground() throws Exception { return RemoteDiscovery.discover(destination, ssh, remoteDirectory); }
            @Override protected void done() {
                try {
                    var results = get();
                    if (results.isEmpty()) { message.setText("未发现远程 Agent；请检查录制目录。"); return; }
                    var chosen = (RemoteDiscovery.RemoteAgent) JOptionPane.showInputDialog(frame, "选择远程 Agent", "发现远程 Agent", JOptionPane.PLAIN_MESSAGE, null, results.toArray(), results.get(0));
                    if (chosen == null) { message.setText("已取消连接。"); return; }
                    openRemote(destination, ssh, chosen.port(), chosen.instance(), secret);
                } catch (Exception error) { Throwable cause = error.getCause() == null ? error : error.getCause(); message.setText("远程发现失败：" + cause.getMessage()); }
            }
        }.execute();
    }

    private void disconnectRemote() {
        if (remoteTarget != null) targets.removeElement(remoteTarget);
        if (remoteTunnel != null) remoteTunnel.close();
        remoteTarget = null; remoteTunnel = null;
    }

    private void installProbe() {
        LocalTargets.Target target = targetList.getSelectedValue();
        if (target == null) { message.setText("请先选择 Agent。"); return; }
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { message.setText("请输入 Agent token。"); return; }
        JTextField owner = new JTextField(), method = new JTextField(), line = new JTextField("-1"), hits = new JTextField("100"), seconds = new JTextField("300");
        JPanel fields = new JPanel(new GridLayout(5, 2, 8, 8));
        fields.add(new JLabel("完整类名")); fields.add(owner); fields.add(new JLabel("方法名")); fields.add(method);
        fields.add(new JLabel("源码行（-1 为所有行）")); fields.add(line); fields.add(new JLabel("最多命中（1–10000）")); fields.add(hits);
        fields.add(new JLabel("有效秒数（1–3600）")); fields.add(seconds);
        if (JOptionPane.showConfirmDialog(frame, fields, "安装请求快照探针", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        final int lineNumber; final long maxHits, lifetime;
        try { lineNumber = Integer.parseInt(line.getText().trim()); maxHits = Long.parseLong(hits.getText().trim()); lifetime = Long.parseLong(seconds.getText().trim()); }
        catch (NumberFormatException invalid) { message.setText("行号、命中次数和有效期必须是数字。"); return; }
        String className = owner.getText().trim(), methodName = method.getText().trim();
        runAsync("正在安装快照探针…", () -> {
            var status = agent.setProbe(target, secret, className, methodName, lineNumber, maxHits, lifetime);
            SwingUtilities.invokeLater(() -> details.setText(new GsonBuilder().setPrettyPrinting().create().toJson(status)));
            return "探针已安装；仅匹配业务包内的请求快照。";
        });
    }

    private void downloadRecordings() {
        LocalTargets.Target target = targetList.getSelectedValue();
        if (target == null) { message.setText("请先选择已连接的 Agent。"); return; }
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { message.setText("请输入 Agent token。"); return; }
        Path destination = Path.of(directory.getText()).toAbsolutePath().normalize();
        message.setText("正在查询目标录制…");
        new SwingWorker<java.util.List<RecordingDownloader.Item>, Void>() {
            @Override protected java.util.List<RecordingDownloader.Item> doInBackground() throws Exception { return new RecordingDownloader().list(target, secret); }
            @Override protected void done() {
                try {
                    var items = get();
                    if (items.isEmpty()) { message.setText("目标没有已完成的录制。"); return; }
                    var selection = (RecordingDownloader.Item) JOptionPane.showInputDialog(frame, "选择要下载的录制", "下载录制", JOptionPane.PLAIN_MESSAGE, null, items.toArray(), items.get(0));
                    if (selection == null) { message.setText("已取消下载。"); return; }
                    runAsync("正在下载并校验录制…", () -> {
                        Path path = new RecordingDownloader().download(target, secret, selection, destination);
                        SwingUtilities.invokeLater(Workbench.this::refresh);
                        return "录制已下载：" + path.getFileName();
                    });
                } catch (Exception error) { Throwable cause = error.getCause() == null ? error : error.getCause(); message.setText("查询录制失败：" + cause.getMessage()); }
            }
        }.execute();
    }

    private void command(String action) {
        LocalTargets.Target selected = targetList.getSelectedValue();
        if (selected == null) { message.setText("请先选择进程。"); return; }
        String secret = new String(token.getPassword());
        if (secret.isEmpty()) { message.setText("请输入该进程的 Agent token。"); return; }
        final CaptureFilter filter;
        try { filter = action.equals("arm") || action.equals("start") ? new CaptureFilter(filterMethod.getText(), filterPath.getText(), filterHeader.getText(), filterValue.getText()) : CaptureFilter.ANY; }
        catch (IllegalArgumentException error) { message.setText("过滤条件无效：" + error.getMessage()); return; }
        runAsync("正在连接 " + selected.name() + "…", () -> {
            var result = action.equals("arm") || action.equals("start") ? agent.capture(selected, secret, action, filter) : agent.send(selected, secret, action);
            String formatted = new GsonBuilder().setPrettyPrinting().create().toJson(result);
            SwingUtilities.invokeLater(() -> details.setText(formatted));
            return "Agent 操作完成：" + action;
        });
    }

    private void openRecording(Path recording) {
        runAsync("正在读取录制…", () -> {
            Path manifest = recording.resolve("recording.json");
            Path metadata = recording.resolve("metadata.properties");
            Path source = Files.isRegularFile(manifest) ? manifest : metadata;
            if (!Files.isRegularFile(source) || Files.size(source) > 1024 * 1024) throw new java.io.IOException("录制摘要不存在或超过 1 MiB");
            String text = Files.readString(source, StandardCharsets.UTF_8);
            SwingUtilities.invokeLater(() -> details.setText(text));
            return "已打开 " + recording.getFileName() + " 的摘要。";
        });
    }

    private void browseHistory() {
        Path selected = recordingList.getSelectedValue();
        if (selected == null) { message.setText("请先选择历史录制。"); return; }
        message.setText("正在建立历史索引…");
        new SwingWorker<StandaloneHistory, Void>() {
            @Override protected StandaloneHistory doInBackground() throws Exception { return StandaloneHistory.open(selected); }
            @Override protected void done() {
                try { showHistory(selected, get()); message.setText("已打开历史录制。"); }
                catch (Exception error) { Throwable cause = error.getCause() == null ? error : error.getCause(); message.setText("打开失败：" + cause.getMessage()); }
            }
        }.execute();
    }

    private void showHistory(Path recording, StandaloneHistory history) {
        JDialog dialog = new JDialog(frame, "历史调试 · " + recording.getFileName(), false);
        DefaultListModel<StandaloneHistory.Call> calls = new DefaultListModel<>();
        history.calls().forEach(calls::addElement);
        JList<StandaloneHistory.Call> callList = new JList<>(calls);
        DefaultListModel<StandaloneHistory.Snapshot> snapshots = new DefaultListModel<>();
        JList<StandaloneHistory.Snapshot> snapshotList = new JList<>(snapshots);
        JTextArea values = new JTextArea(); values.setEditable(false);
        values.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        JLabel pageLabel = new JLabel();
        int[] offset = {0};
        Runnable page = () -> {
            snapshots.clear(); history.snapshots(offset[0], 200).forEach(snapshots::addElement);
            pageLabel.setText("快照 " + (history.snapshotCount() == 0 ? 0 : offset[0] + 1) + "–" + Math.min(offset[0] + 200, history.snapshotCount()) + " / " + history.snapshotCount());
        };
        page.run();
        snapshotList.addListSelectionListener(event -> {
            var selected = snapshotList.getSelectedValue();
            if (event.getValueIsAdjusting() || selected == null) return;
            values.setText("正在读取快照…");
            new SwingWorker<String, Void>() {
                @Override protected String doInBackground() {
                    StringBuilder text = new StringBuilder("快照 #" + selected.id() + "  调用 #" + selected.callId() + "  行 " + selected.line());
                    text.append("\n调用栈: ").append(history.stack(selected.id())).append("\n\n捕获变量\n");
                    for (var variable : history.variables(selected.id())) text.append(variable.name()).append(" = ").append(variable.json()).append('\n');
                    return text.toString();
                }
                @Override protected void done() {
                    if (snapshotList.getSelectedValue() != selected) return;
                    try { values.setText(get()); values.setCaretPosition(0); }
                    catch (Exception error) { values.setText("读取快照失败：" + error.getMessage()); }
                }
            }.execute();
        });
        JPanel pages = new JPanel(new FlowLayout(FlowLayout.LEFT));
        button(pages, "上一页", () -> { offset[0] = Math.max(0, offset[0] - 200); page.run(); });
        button(pages, "下一页", () -> { if (offset[0] + 200 < history.snapshotCount()) offset[0] += 200; page.run(); });
        pages.add(pageLabel);
        JPanel timeline = new JPanel(new BorderLayout()); timeline.add(new JScrollPane(snapshotList)); timeline.add(pages, BorderLayout.SOUTH);
        JSplitPane left = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(callList), timeline); left.setResizeWeight(.5);
        JSplitPane body = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, new JScrollPane(values)); body.setResizeWeight(.4);
        dialog.add(body, BorderLayout.CENTER);
        if (!history.diagnostics().isEmpty()) dialog.add(new JLabel("录制诊断：" + String.join("; ", history.diagnostics())), BorderLayout.SOUTH);
        dialog.setSize(1050, 700); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
    }

    private void runAsync(String pending, Callable<String> task) {
        message.setText(pending);
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception { return task.call(); }
            @Override protected void done() {
                try { message.setText(get()); }
                catch (Exception error) { Throwable cause = error.getCause() == null ? error : error.getCause(); message.setText("操作失败：" + cause.getMessage()); }
            }
        }.execute();
    }
}
