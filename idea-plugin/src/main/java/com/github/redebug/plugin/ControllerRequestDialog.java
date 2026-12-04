package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.module.Module;
import javax.swing.*;
import java.awt.*;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.UUID;

/** Sends explicit user-authored requests, optionally through an IDEA debug process. */
final class ControllerRequestDialog extends DialogWrapper {
    private SwingWorker<String, ReDebugBundle.Presentation> requestWorker;

    @Override public void doCancelAction() {
        if (requestWorker != null) requestWorker.cancel(true);
        super.doCancelAction();
    }

    private final Project project;
    private final IdeaApplicationTools applications;
    private final List<IdeaApplicationTools.DebugConfiguration> configurations;
    private final JComboBox<ControllerEndpoints.Endpoint> endpoints;
    private final JComboBox<String> method = new JComboBox<>(new String[]{"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"});
    private final JTextField url = new JTextField();
    private final JTextArea headers = new JTextArea("Content-Type: application/json", 3, 60);
    private final JTextArea body = new JTextArea(6, 60);
    private final JTextArea result = new JTextArea(10, 60);
    private final JComboBox<Object> agents = new JComboBox<>();
    private final JButton send = ReDebugBundle.button("controller.send"),
        record = ReDebugBundle.button("controller.sendAndRecord"),
        debug = ReDebugBundle.button("controller.debugRequest");

    ControllerRequestDialog(Project project, List<ControllerEndpoints.Endpoint> choices, Module module) {
        super(project, false);
        this.project = project;
        applications = new IdeaApplicationTools(project);
        configurations = applications.debugConfigurations(module);
        setModal(false);
        endpoints = new JComboBox<>(choices.toArray(ControllerEndpoints.Endpoint[]::new));
        agents.addItem(ReDebugBundle.message("controller.currentControlPort"));
        try {
            for (AgentEndpoint endpoint : AgentEndpoint.discover(RecorderSettings.getInstance(project).outputDirectoryPath()))
                agents.addItem(endpoint);
        } catch (Exception failure) { ReDebugBundle.text(result, "controller.discoveryFailed", failure.getMessage()); }
        endpoints.addActionListener(event -> selectEndpoint());
        selectEndpoint();
        result.setEditable(false);
        result.setLineWrap(true);
        send.addActionListener(event -> execute(false, null));
        record.addActionListener(event -> execute(true, null));
        debug.addActionListener(event -> debugRequest());
        setTitle(ReDebugBundle.message("controller.title"));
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
        fields.add(ReDebugBundle.label("controller.intro"));
        fields.add(endpoints);
        fields.add(ReDebugBundle.label("controller.urlLabel"));
        fields.add(url); fields.add(method);
        fields.add(ReDebugBundle.label("controller.targetAgentLabel")); fields.add(agents);
        fields.add(ReDebugBundle.label("controller.headersLabel"));
        fields.add(new JScrollPane(headers));
        for (Component component : fields.getComponents())
            if (component instanceof JComponent field) field.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(fields, BorderLayout.NORTH);
        JPanel content = new JPanel(new BorderLayout(4, 4));
        content.add(new JScrollPane(body), BorderLayout.NORTH);
        content.add(new JScrollPane(result), BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(send); actions.add(record);
        if (!configurations.isEmpty()) actions.add(debug);
        content.add(actions, BorderLayout.SOUTH);
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    @Override protected Action[] createActions() { return new Action[]{getCancelAction()}; }

    private void debugRequest() {
        Object selected = configurations.size() == 1 ? configurations.get(0) : JOptionPane.showInputDialog(
            debug, ReDebugBundle.message("controller.chooseDebugConfiguration"), debug.getText(),
            JOptionPane.QUESTION_MESSAGE, null, configurations.toArray(), configurations.get(0));
        if (selected instanceof IdeaApplicationTools.DebugConfiguration configuration) execute(true, configuration.id());
    }

    private void execute(boolean capture, String configuration) {
        final HttpRequest request;
        final AgentControlClient selectedControl;
        final RecorderSettings.Data settings;
        final java.nio.file.Path recordings;
        try {
            String id = capture ? UUID.randomUUID().toString() : "";
            request = ControllerRequestSupport.request((String) method.getSelectedItem(), url.getText(), headers.getText(), body.getText(),
                id, configuration == null ? RequestReplayer.REQUEST_TIMEOUT : RequestReplayer.DEBUG_REQUEST_TIMEOUT);
            var recorder = RecorderSettings.getInstance(project);
            settings = AgentControlClient.snapshot(recorder.data());
            recordings = recorder.outputDirectoryPath();
            if (configuration != null) {
                LocalApplicationReadiness.requireLocalHttp(request.uri());
                if (applications.debugPid(configuration) == null) applications.start(configuration, "debug");
            }
            Object selected = agents.getSelectedItem();
            selectedControl = selected instanceof AgentEndpoint endpoint ? new AgentControlClient(settings, endpoint) : new AgentControlClient(settings);
        } catch (Exception invalid) { ReDebugBundle.raw(result, invalid.getMessage()); return; }
        send.setEnabled(false); record.setEnabled(false); debug.setEnabled(false);
        ReDebugBundle.text(result, capture ? "controller.preparing" : "controller.sending");
        requestWorker = new SwingWorker<>() {
            private volatile String stage = configuration == null ? "controller.sending" : "controller.waitingProcess";

            private void stage(String key, Object... args) {
                stage = key;
                publish(ReDebugBundle.term(key, args));
            }

            @Override protected void process(List<ReDebugBundle.Presentation> updates) {
                if (!isDone() && !project.isDisposed()) ReDebugBundle.content(result, updates.get(updates.size() - 1));
            }
            @Override protected String doInBackground() throws Exception {
                AgentControlClient control = selectedControl;
                if (configuration != null) {
                    var endpoint = applications.awaitDebugAgent(configuration, recordings, request.uri(), key -> stage(key));
                    control = new AgentControlClient(settings, endpoint);
                    stage("controller.checkingAgent");
                    control.status();
                }
                boolean armed = false;
                try {
                    if (capture) {
                        stage("controller.arming");
                        armed = true;
                        control.arm(request.method(), request.uri().getRawPath(), "X-ReDebug-Request-ID",
                            request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow());
                    }
                    if (configuration != null) {
                        stage("controller.waitingDebugResponse", request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow());
                    } else stage("controller.sending");
                    String response;
                    if (configuration != null) {
                        String requestId = request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow();
                        try (var observation = DebugRequestObservation.start(control, requestId,
                                () -> stage("controller.requestObserved", requestId))) {
                            response = RequestReplayer.send(request);
                        }
                    } else response = RequestReplayer.send(request);
                    return response + (capture
                        ? ReDebugBundle.message("controller.sent") + "\nX-ReDebug-Request-ID: "
                            + request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow()
                        : "");
                } finally {
                    if (armed) control.disarmAfterRequest(request.headers().firstValue("X-ReDebug-Request-ID").orElseThrow());
                }
            }
            @Override protected void done() {
                requestWorker = null;
                if (isCancelled() || project.isDisposed()) return;
                send.setEnabled(true); record.setEnabled(true); debug.setEnabled(true);
                try { ReDebugBundle.raw(result, get()); }
                catch (Exception failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    ReDebugBundle.text(result, "controller.stageFailed", ReDebugBundle.message(stage,
                        request.headers().firstValue("X-ReDebug-Request-ID").orElse("")), cause.getMessage());
                }
            }
        };
        requestWorker.execute();
    }
}
