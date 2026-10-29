package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import javax.swing.*;
import java.awt.*;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.UUID;

/** Sends explicit user-authored requests without launching a run configuration. */
final class ControllerRequestDialog extends DialogWrapper {
    private final Project project;
    private final JComboBox<ControllerEndpoints.Endpoint> endpoints;
    private final JComboBox<String> method = new JComboBox<>(new String[]{"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"});
    private final JTextField url = new JTextField();
    private final JTextArea headers = new JTextArea("Content-Type: application/json", 3, 60);
    private final JTextArea body = new JTextArea(6, 60);
    private final JTextArea result = new JTextArea(10, 60);
    private final JComboBox<Object> agents = new JComboBox<>();
    private final JButton send = new JButton("发送请求"), record = new JButton("调用并记录");

    ControllerRequestDialog(Project project, List<ControllerEndpoints.Endpoint> choices) {
        super(project, false);
        this.project = project;
        endpoints = new JComboBox<>(choices.toArray(ControllerEndpoints.Endpoint[]::new));
        agents.addItem("使用 ReDebug 当前控制端口配置");
        try {
            for (AgentEndpoint endpoint : AgentEndpoint.discover(RecorderSettings.getInstance(project).outputDirectoryPath()))
                agents.addItem(endpoint);
        } catch (Exception failure) { result.setText("进程发现失败：" + failure.getMessage()); }
        endpoints.addActionListener(event -> selectEndpoint());
        selectEndpoint();
        result.setEditable(false);
        result.setLineWrap(true);
        send.addActionListener(event -> execute(false));
        record.addActionListener(event -> execute(true));
        setTitle("ReDebug · Controller 接口调用");
        init();
    }

    private void selectEndpoint() {
        ControllerEndpoints.Endpoint endpoint = (ControllerEndpoints.Endpoint) endpoints.getSelectedItem();
        if (endpoint == null) return;
        method.setSelectedItem(endpoint.method());
        String base = RecorderSettings.getInstance(project).data().replayBaseUrl;
        if (base == null || base.isBlank()) base = "http://localhost:8080";
        url.setText((base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + endpoint.path());
    }

    @Override protected JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        JPanel fields = new JPanel();
        fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
        fields.add(new JLabel("运行中的 HTTP 服务；录制需已加载 Agent，并配置业务包及本地录制目录。"));
        fields.add(endpoints);
        fields.add(new JLabel("请求 URL（替换路径变量，补充查询参数、context-path）"));
        fields.add(url); fields.add(method);
        fields.add(new JLabel("录制目标 Agent（必须与 HTTP 服务对应）")); fields.add(agents);
        fields.add(new JLabel("请求头：每行 Name: Value；请求体在下方编辑"));
        fields.add(new JScrollPane(headers));
        for (Component component : fields.getComponents())
            if (component instanceof JComponent field) field.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(fields, BorderLayout.NORTH);
        JPanel content = new JPanel(new BorderLayout(4, 4));
        content.add(new JScrollPane(body), BorderLayout.NORTH);
        content.add(new JScrollPane(result), BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(send); actions.add(record);
        content.add(actions, BorderLayout.SOUTH);
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    @Override protected Action[] createActions() { return new Action[]{getCancelAction()}; }

    private void execute(boolean capture) {
        final HttpRequest request;
        final AgentControlClient control;
        try {
            String id = capture ? UUID.randomUUID().toString() : "";
            request = ControllerRequestSupport.request((String) method.getSelectedItem(), url.getText(), headers.getText(), body.getText(), id);
            var settings = RecorderSettings.getInstance(project).data();
            Object selected = agents.getSelectedItem();
            control = selected instanceof AgentEndpoint endpoint ? new AgentControlClient(settings, endpoint) : new AgentControlClient(settings);
        } catch (Exception invalid) { result.setText(invalid.getMessage()); return; }
        send.setEnabled(false); record.setEnabled(false);
        result.setText(capture ? "准备录制并发送请求…" : "发送请求…");
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                boolean armed = false;
                try {
                    if (capture) {
                        control.arm(request.method(), request.uri().getRawPath(), "X-ReDebug-Request-ID",
                            request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow());
                        armed = true;
                    }
                    return RequestReplayer.send(request) + (capture
                        ? "\n\n请求已发送。等待异步任务及写盘完成后，在 ReDebug 刷新本地录制查看调用栈与变量。"
                        : "");
                } finally {
                    if (armed) control.disarm();
                }
            }
            @Override protected void done() {
                if (project.isDisposed()) return;
                send.setEnabled(true); record.setEnabled(true);
                try { result.setText(get()); }
                catch (Exception failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    result.setText("调用失败：" + cause.getMessage());
                }
            }
        }.execute();
    }
}
