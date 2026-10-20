package com.github.redebug.plugin;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTabbedPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public final class ReDebugToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        ReDebugPanel panel = new ReDebugPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel.root, "", false);
        content.setDisposer(panel::close);
        toolWindow.getContentManager().addContent(content);
        panel.refresh();
    }

    static final class ReDebugPanel implements AutoCloseable {
        private final Project project;
        private final RecorderSettings settings;
        private final JPanel root = new JPanel(new BorderLayout(8, 8));
        private final JCheckBox enabled = new JCheckBox("Inject recorder into Java run/debug configurations");
        private final JTextField output = new JTextField();
        private final JTextField packages = new JTextField();
        private final JTextField baseUrl = new JTextField();
        private final JTextField port = new JTextField();
        private final JTextField asyncWait = new JTextField();
        private final JComboBox<String> stackMode = new JComboBox<String>(new String[]{"trace", "full"});
        private final JLabel status = new JLabel("Offline history browser");
        private final DefaultListModel<RecordingSummary> recordings = new DefaultListModel<RecordingSummary>();
        private final JList<RecordingSummary> recordingList = new JList<RecordingSummary>(recordings);
        private final JTextArea details = new JTextArea();
        private final JTextArea replayResult = new JTextArea();
        private final CallGraphCanvas graph = new CallGraphCanvas();
        private final HistoryDebugPanel history;
        private final JPanel online = new JPanel(new BorderLayout());
        private long refreshVersion;
        private boolean closed;
        private final JTabbedPane inspector = new JTabbedPane();
        private final SourceResolver sourceResolver;

        ReDebugPanel(Project project) {
            this.project = project;
            this.sourceResolver = new SourceResolver(project);
            this.settings = RecorderSettings.getInstance(project);
            this.history = new HistoryDebugPanel(sourceResolver, graph::select);
            root.putClientProperty(OpenNativeHistoryAction.CALLBACK, (Runnable) this::openNativeHistory);
            root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            JPanel settingsSection = new JPanel(new BorderLayout());
            JPanel settingsForm = createSettings();
            settingsForm.setVisible(false);
            JButton toggleSettings = new JButton("Recorder settings");
            toggleSettings.addActionListener(event -> {
                settingsForm.setVisible(!settingsForm.isVisible()); root.revalidate();
            });
            settingsSection.add(toggleSettings, BorderLayout.NORTH);
            settingsSection.add(settingsForm, BorderLayout.CENTER);
            root.add(settingsSection, BorderLayout.NORTH);
            root.add(createRecordings(), BorderLayout.CENTER);
            root.add(createActions(), BorderLayout.SOUTH);
            loadSettings();
            graph.setSelectionListener(history::selectCall);
        }

        JPanel component() { return root; }
        HistoryDebugPanel history() { return history; }
        @Override public void close() { closed = true; refreshVersion++; history.close(); }

        private JPanel createSettings() {
            JPanel panel = new JPanel(new GridBagLayout());
            GridBagConstraints constraints = new GridBagConstraints();
            constraints.insets = new Insets(2, 2, 2, 2);
            constraints.fill = GridBagConstraints.HORIZONTAL;
            constraints.weightx = 1;
            constraints.gridx = 0;
            constraints.gridy = 0;
            constraints.gridwidth = 3;
            panel.add(enabled, constraints);

            addRow(panel, constraints, 1, "Recordings", output, browseButton());
            addRow(panel, constraints, 2, "App packages", packages, new JLabel("comma-separated"));
            addRow(panel, constraints, 3, "Replay base URL", baseUrl, new JLabel("optional"));
            addRow(panel, constraints, 4, "Control port", port, stackMode);
            addRow(panel, constraints, 5, "Async wait (ms)", asyncWait, new JLabel("after the request completes"));
            return panel;
        }

        private static void addRow(JPanel panel, GridBagConstraints constraints, int row,
                                   String label, java.awt.Component field, java.awt.Component tail) {
            constraints.gridy = row;
            constraints.gridwidth = 1;
            constraints.weightx = 0;
            constraints.gridx = 0;
            panel.add(new JLabel(label), constraints);
            constraints.weightx = 1;
            constraints.gridx = 1;
            panel.add(field, constraints);
            constraints.weightx = 0;
            constraints.gridx = 2;
            panel.add(tail, constraints);
        }

        private JButton browseButton() {
            JButton button = new JButton("Browse");
            button.addActionListener(event -> {
                JFileChooser chooser = new JFileChooser(output.getText());
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (chooser.showOpenDialog(root) == JFileChooser.APPROVE_OPTION) {
                    output.setText(chooser.getSelectedFile().getAbsolutePath());
                }
            });
            return button;
        }

        private JSplitPane createRecordings() {
            recordingList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            recordingList.addListSelectionListener(event -> {
                if (!event.getValueIsAdjusting()) showSelected();
            });
            details.setEditable(false);
            details.setLineWrap(false);
            inspector.addTab("Read-only debug", history);
            inspector.addTab("Details", new JScrollPane(details));
            replayResult.setEditable(false);
            JPanel onlineActions = new JPanel(new WrappingFlowLayout());
            JButton arm = new JButton("Record next request");
            JButton stop = new JButton("Stop recording");
            JButton check = new JButton("Check Agent");
            JButton resend = new JButton("Resend HTTP request");
            JButton recordResend = new JButton("Record + resend HTTP request");
            arm.addActionListener(event -> control("arm"));
            stop.addActionListener(event -> control("disarm"));
            check.addActionListener(event -> { if (onlineActive() && saveSettings()) updateAgentStatus(); });
            resend.addActionListener(event -> replay(false));
            recordResend.addActionListener(event -> replay(true));
            for (JButton button : new JButton[]{arm, stop, check, resend, recordResend}) onlineActions.add(button);
            JPanel onlineHeader = new JPanel(new BorderLayout());
            onlineHeader.add(new JLabel("Online actions execute requests and may change application data."), BorderLayout.NORTH);
            onlineHeader.add(onlineActions, BorderLayout.CENTER);
            online.add(onlineHeader, BorderLayout.NORTH);
            online.add(new JScrollPane(replayResult), BorderLayout.CENTER);
            inspector.addTab("Online operations", online);
            JScrollPane graphScroll = new JScrollPane(graph);
            graphScroll.setPreferredSize(new java.awt.Dimension(800, 160));
            graphScroll.setMinimumSize(new java.awt.Dimension(100, 70));
            inspector.setPreferredSize(new java.awt.Dimension(800, 550));
            JSplitPane graphAndInspector = new JSplitPane(JSplitPane.VERTICAL_SPLIT, graphScroll, inspector);
            graphAndInspector.setResizeWeight(0.2);
            JScrollPane recordingScroll = new JScrollPane(recordingList);
            recordingScroll.setMinimumSize(new java.awt.Dimension(100, 100));
            recordingScroll.setPreferredSize(new java.awt.Dimension(140, 400));
            graphAndInspector.setMinimumSize(new java.awt.Dimension(320, 300));
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, recordingScroll, graphAndInspector);
            split.setResizeWeight(0.15);
            split.setDividerLocation(140);
            return split;
        }

        private JPanel createActions() {
            JPanel panel = new JPanel(new BorderLayout());
            JPanel buttons = new JPanel(new WrappingFlowLayout());
            JButton save = new JButton("Save settings");
            JButton refresh = new JButton("Refresh local recordings");
            JButton fitGraph = new JButton("Fit graph");
            JButton nativeDebug = new JButton("Open in IDEA Debugger");
            nativeDebug.addActionListener(event -> openNativeHistory());
            save.addActionListener(event -> saveSettings());
            refresh.addActionListener(event -> refresh());
            fitGraph.addActionListener(event -> graph.fit());
            buttons.add(save); buttons.add(refresh); buttons.add(fitGraph);
            buttons.add(nativeDebug);
            panel.add(buttons, BorderLayout.CENTER); panel.add(status, BorderLayout.SOUTH);
            return panel;
        }

        private void openNativeHistory() {
            sourceResolver.clear();
            NativeHistoryDebugger.open(project, history.session());
        }

        private boolean onlineActive() { return inspector.getSelectedComponent() == online; }

        private void loadSettings() {
            RecorderSettings.Data data = settings.data();
            enabled.setSelected(data.enabled);
            output.setText(data.outputDirectory);
            packages.setText(data.includePackages);
            baseUrl.setText(data.replayBaseUrl);
            port.setText(Integer.toString(data.controlPort));
            asyncWait.setText(Long.toString(data.asyncWaitMillis));
            stackMode.setSelectedItem(data.stackMode);
        }

        private boolean saveSettings() {
            RecorderSettings.Data data = settings.data();
            int controlPort;
            try {
                controlPort = Integer.parseInt(port.getText().trim());
                if (controlPort < 1 || controlPort > 65535) {
                    throw new NumberFormatException("port out of range");
                }
            } catch (NumberFormatException exception) {
                showError("Control port must be between 1 and 65535.");
                return false;
            }
            long asyncWaitMillis;
            try {
                asyncWaitMillis = Long.parseLong(asyncWait.getText().trim());
                if (asyncWaitMillis < 100 || asyncWaitMillis > 3_600_000) throw new NumberFormatException("wait out of range");
            } catch (NumberFormatException exception) {
                showError("Async wait must be between 100 and 3600000 milliseconds.");
                return false;
            }
            try {
                if (output.getText().trim().isEmpty()) throw new IllegalArgumentException("Recordings directory is required.");
                Paths.get(output.getText().trim());
                if (!baseUrl.getText().trim().isEmpty()) RequestReplayer.validateBaseUrl(baseUrl.getText().trim());
            } catch (IllegalArgumentException exception) {
                showError(exception.getMessage());
                return false;
            }
            data.controlPort = controlPort;
            data.asyncWaitMillis = asyncWaitMillis;
            data.enabled = enabled.isSelected();
            data.outputDirectory = output.getText().trim();
            data.includePackages = packages.getText().trim();
            data.replayBaseUrl = baseUrl.getText().trim();
            data.stackMode = String.valueOf(stackMode.getSelectedItem());
            status.setText("Settings saved. Restart the target application to apply Agent changes.");
            return true;
        }

        private void control(String action) {
            if (!onlineActive() || !saveSettings()) return;
            status.setText("Agent: connecting...");
            runAsync(() -> {
                AgentControlClient client = new AgentControlClient(settings.data());
                return "arm".equals(action) ? client.arm() : client.disarm();
            }, result -> {
                status.setText("Agent: " + result);
                if ("disarm".equals(action)) refresh();
            });
        }

        void refresh() {
            final Path directory;
            try {
                if (output.getText().trim().isEmpty()) throw new IllegalArgumentException("Recordings directory is required.");
                directory = Paths.get(com.intellij.openapi.components.PathMacroManager.getInstance(project)
                    .expandPath(output.getText().trim())).toAbsolutePath();
            } catch (IllegalArgumentException exception) { showError(exception.getMessage()); return; }
            long version = ++refreshVersion;
            RecordingSummary selected = recordingList.getSelectedValue();
            status.setText("Loading recordings...");
            runAsync(() -> loadRecordings(directory), summaries -> {
                if (version != refreshVersion) return;
                recordings.clear();
                for (RecordingSummary summary : summaries) recordings.addElement(summary);
                int index = 0;
                if (selected != null) {
                    for (int i = 0; i < recordings.size(); i++) {
                        if (recordings.get(i).directory.equals(selected.directory)) { index = i; break; }
                    }
                }
                if (!recordings.isEmpty()) recordingList.setSelectedIndex(index);
                status.setText(recordings.size() + " recording(s)");
            });
        }

        private static List<RecordingSummary> loadRecordings(Path root) throws IOException {
            List<RecordingSummary> result = new ArrayList<RecordingSummary>();
            if (!Files.isDirectory(root)) return result;
            try (Stream<Path> paths = Files.list(root)) {
                paths.filter(Files::isDirectory)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .filter(path -> Files.isRegularFile(path.resolve("metadata.properties"))
                        || Files.isRegularFile(path.resolve("recording.json")))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .forEach(path -> {
                        try {
                            result.add(RecordingSummary.load(path));
                        } catch (IOException | RuntimeException ignored) {
                            // Ignore incomplete or manually edited recordings.
                        }
                    });
            }
            return result;
        }

        private void updateAgentStatus() {
            AgentControlClient client = new AgentControlClient(settings.data());
            runAsync(client::status,
                result -> status.setText("Agent: " + result),
                exception -> status.setText("Agent offline: " + client.connectionHelp()));
        }

        private void showSelected() {
            RecordingSummary selected = recordingList.getSelectedValue();
            history.reset();
            graph.setTrace(new RequestTrace(null, 2, java.util.Collections.emptyMap(), java.util.Collections.emptyMap()));
            details.setText("");
            if (selected == null) return;
            history.open(selected.directory, trace -> {
                graph.setTrace(trace);
                details.setText(recordingHeader(selected, trace));
            });
        }

        private static String recordingHeader(RecordingSummary recording, RequestTrace trace) {
            return recording.method() + " " + recording.url() + "\nSchema: v" + trace.schemaVersion
                + "\nCalls: " + trace.calls.size() + "\nRecorded at: " + recording.metadata.getProperty("started.at", "")
                + "\nResponse: " + recording.metadata.getProperty("response.status", "unknown")
                + "\nDuration (ns): " + recording.metadata.getProperty("duration.nanos", "unknown")
                + "\nTrace truncated: " + recording.metadata.getProperty("trace.truncated", "unknown")
                + "\nTruncation reason: " + recording.metadata.getProperty("trace.truncation.reason", "")
                + "\nAsync rejected / cancelled / timed out / dropped: "
                + recording.metadata.getProperty("async.rejected", "0") + " / "
                + recording.metadata.getProperty("async.cancelled", "0") + " / "
                + recording.metadata.getProperty("async.timed.out", "0") + " / "
                + recording.metadata.getProperty("async.dropped", "0")
                + "\nRequest body truncated: " + recording.metadata.getProperty("request.body.truncated", "unknown");
        }

        private void replay(boolean armFirst) {
            if (!onlineActive()) return;
            RecordingSummary selected = recordingList.getSelectedValue();
            if (selected == null) {
                showError("Select a recording first.");
                return;
            }
            if (!saveSettings()) return;
            final String replayBase = settings.data().replayBaseUrl;
            final java.net.URI target;
            try { target = RequestReplayer.targetUri(selected.url(), replayBase); }
            catch (IllegalArgumentException exception) { showError(exception.getMessage()); return; }
            String warning = "This sends " + selected.method() + " " + target
                + " again and may repeat database or external side effects.";
            if (Messages.showYesNoDialog(project, warning, "Replay Recorded Request",
                Messages.getWarningIcon()) != Messages.YES) return;

            status.setText(armFirst ? "Arming recorder and replaying..." : "Replaying...");
            runAsync(() -> {
                RequestReplayer.validateRecording(selected);
                if (armFirst) new AgentControlClient(settings.data()).arm();
                return RequestReplayer.replay(selected, replayBase);
            }, result -> {
                replayResult.setText(selected.method() + " " + target + "\n\n" + result);
                replayResult.setCaretPosition(0);
                inspector.setSelectedIndex(2);
                status.setText("Replay completed");
                if (armFirst) refresh();
            });
        }

        private <T> void runAsync(CheckedSupplier<T> operation, java.util.function.Consumer<T> success) {
            runAsync(operation, success, exception -> showError(exception.getMessage() == null
                ? exception.toString() : exception.getMessage()));
        }

        private <T> void runAsync(CheckedSupplier<T> operation,
                                  java.util.function.Consumer<T> success,
                                  java.util.function.Consumer<Exception> failure) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                try {
                    T result = operation.get();
                    SwingUtilities.invokeLater(() -> { if (!closed && !project.isDisposed()) success.accept(result); });
                } catch (Exception exception) {
                    SwingUtilities.invokeLater(() -> { if (!closed && !project.isDisposed()) failure.accept(exception); });
                }
            });
        }

        private void showError(String message) {
            status.setText("Error: " + message);
            Messages.showErrorDialog(project, message, "ReDebug");
        }
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }
}
