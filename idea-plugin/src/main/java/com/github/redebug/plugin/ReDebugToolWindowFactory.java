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
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

public final class ReDebugToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        ReDebugPanel panel = new ReDebugPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel.root, "", false);
        toolWindow.getContentManager().addContent(content);
        panel.refresh();
    }

    private static final class ReDebugPanel {
        private final Project project;
        private final RecorderSettings settings;
        private final JPanel root = new JPanel(new BorderLayout(8, 8));
        private final JCheckBox enabled = new JCheckBox("Inject recorder into Java run/debug configurations");
        private final JTextField output = new JTextField();
        private final JTextField packages = new JTextField();
        private final JTextField baseUrl = new JTextField();
        private final JTextField port = new JTextField();
        private final JComboBox<String> stackMode = new JComboBox<String>(new String[]{"trace", "full"});
        private final JLabel status = new JLabel("Agent: unknown");
        private final DefaultListModel<RecordingSummary> recordings = new DefaultListModel<RecordingSummary>();
        private final JList<RecordingSummary> recordingList = new JList<RecordingSummary>(recordings);
        private final JTextArea details = new JTextArea();
        private final CallGraphCanvas graph = new CallGraphCanvas();
        private final DefaultListModel<FrameSnapshot> frameModel = new DefaultListModel<FrameSnapshot>();
        private final JList<FrameSnapshot> frameList = new JList<FrameSnapshot>(frameModel);
        private final DefaultListModel<String> stackModel = new DefaultListModel<String>();
        private final JList<String> callStack = new JList<String>(stackModel);
        private final DefaultListModel<CapturedValue> variableModel = new DefaultListModel<CapturedValue>();
        private final JList<CapturedValue> variables = new JList<CapturedValue>(variableModel);
        private final RecordingRepository repository = new RecordingRepository();
        private final SourceResolver sourceResolver;
        private RequestTrace currentTrace;
        private CallNode currentCall;

        private ReDebugPanel(Project project) {
            this.project = project;
            this.sourceResolver = new SourceResolver(project);
            this.settings = RecorderSettings.getInstance(project);
            root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            root.add(createSettings(), BorderLayout.NORTH);
            root.add(createRecordings(), BorderLayout.CENTER);
            root.add(createActions(), BorderLayout.SOUTH);
            loadSettings();
            graph.setSelectionListener(this::selectCall);
            frameList.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) selectFrame(frameList.getSelectedValue()); });
        }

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
            JTabbedPane inspector = new JTabbedPane();
            JSplitPane framesAndVariables = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                new JScrollPane(frameList), new JScrollPane(variables));
            framesAndVariables.setResizeWeight(0.35);
            JSplitPane history = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(callStack), framesAndVariables);
            history.setResizeWeight(0.3);
            inspector.addTab("History", history);
            inspector.addTab("Details", new JScrollPane(details));
            JSplitPane graphAndInspector = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(graph), inspector);
            graphAndInspector.setResizeWeight(0.66);
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                new JScrollPane(recordingList), graphAndInspector);
            split.setResizeWeight(0.23);
            return split;
        }

        private JPanel createActions() {
            JPanel panel = new JPanel(new BorderLayout());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            JButton save = new JButton("Save");
            JButton arm = new JButton("Record next request");
            JButton disarm = new JButton("Stop");
            JButton refresh = new JButton("Refresh");
            JButton replay = new JButton("Replay");
            JButton debugReplay = new JButton("Record + replay");
            JButton previousFrame = new JButton("Previous frame");
            JButton nextFrame = new JButton("Next frame");
            JButton fitGraph = new JButton("Fit graph");

            save.addActionListener(event -> saveSettings());
            arm.addActionListener(event -> control("arm"));
            disarm.addActionListener(event -> control("disarm"));
            refresh.addActionListener(event -> refresh());
            replay.addActionListener(event -> replay(false));
            debugReplay.addActionListener(event -> replay(true));
            previousFrame.addActionListener(event -> moveFrame(-1));
            nextFrame.addActionListener(event -> moveFrame(1));
            fitGraph.addActionListener(event -> graph.fit());

            buttons.add(save);
            buttons.add(arm);
            buttons.add(disarm);
            buttons.add(refresh);
            buttons.add(replay);
            buttons.add(debugReplay);
            buttons.add(previousFrame);
            buttons.add(nextFrame);
            buttons.add(fitGraph);
            panel.add(buttons, BorderLayout.CENTER);
            panel.add(status, BorderLayout.SOUTH);
            return panel;
        }

        private void moveFrame(int delta) {
            if (frameModel.isEmpty()) return;
            int current = Math.max(0, frameList.getSelectedIndex());
            frameList.setSelectedIndex(Math.max(0, Math.min(frameModel.size() - 1, current + delta)));
            frameList.ensureIndexIsVisible(frameList.getSelectedIndex());
        }

        private void loadSettings() {
            RecorderSettings.Data data = settings.data();
            enabled.setSelected(data.enabled);
            output.setText(data.outputDirectory);
            packages.setText(data.includePackages);
            baseUrl.setText(data.replayBaseUrl);
            port.setText(Integer.toString(data.controlPort));
            stackMode.setSelectedItem(data.stackMode);
        }

        private boolean saveSettings() {
            RecorderSettings.Data data = settings.data();
            try {
                data.controlPort = Integer.parseInt(port.getText().trim());
                if (data.controlPort < 1 || data.controlPort > 65535) {
                    throw new NumberFormatException("port out of range");
                }
            } catch (NumberFormatException exception) {
                showError("Control port must be between 1 and 65535.");
                return false;
            }
            data.enabled = enabled.isSelected();
            data.outputDirectory = output.getText().trim();
            data.includePackages = packages.getText().trim();
            data.replayBaseUrl = baseUrl.getText().trim();
            data.stackMode = String.valueOf(stackMode.getSelectedItem());
            status.setText("Settings saved. Restart the target application to apply Agent changes.");
            return true;
        }

        private void control(String action) {
            if (!saveSettings()) return;
            status.setText("Agent: connecting...");
            runAsync(() -> {
                AgentControlClient client = new AgentControlClient(settings.data());
                return "arm".equals(action) ? client.arm() : client.disarm();
            }, result -> {
                status.setText("Agent: " + result);
                if ("disarm".equals(action)) refresh();
            });
        }

        private void refresh() {
            if (!saveSettings()) return;
            Path directory = settings.outputDirectoryPath();
            status.setText("Loading recordings...");
            runAsync(() -> loadRecordings(directory), summaries -> {
                recordings.clear();
                for (RecordingSummary summary : summaries) recordings.addElement(summary);
                status.setText(recordings.size() + " recording(s)");
                updateAgentStatus();
            });
        }

        private static List<RecordingSummary> loadRecordings(Path root) throws IOException {
            List<RecordingSummary> result = new ArrayList<RecordingSummary>();
            if (!Files.isDirectory(root)) return result;
            try (Stream<Path> paths = Files.list(root)) {
                paths.filter(Files::isDirectory)
                    .filter(path -> Files.isRegularFile(path.resolve("metadata.properties"))
                        || Files.isRegularFile(path.resolve("recording.json")))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .forEach(path -> {
                        try {
                            result.add(RecordingSummary.load(path));
                        } catch (IOException ignored) {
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
            if (selected == null) {
                details.setText("");
                return;
            }
            runAsync(() -> repository.open(selected.directory), trace -> {
                currentTrace = trace;
                graph.setTrace(trace);
                details.setText(recordingHeader(selected, trace));
                if (!trace.roots().isEmpty()) selectCall(trace.roots().get(0));
            });
        }

        private static String recordingHeader(RecordingSummary recording, RequestTrace trace) {
            return recording.method() + " " + recording.url() + "\nSchema: v" + trace.schemaVersion
                + "\nCalls: " + trace.calls.size() + "\nRecorded at: " + recording.metadata.getProperty("started.at", "");
        }

        private void selectCall(CallNode call) {
            if (call == null || currentTrace == null) return;
            currentCall = call;
            frameModel.clear(); stackModel.clear(); variableModel.clear();
            List<FrameSnapshot> frames = currentTrace.frames.get(call.callId);
            if (frames != null) for (FrameSnapshot frame : frames) frameModel.addElement(frame);
            CallNode cursor = call;
            while (cursor != null) {
                stackModel.add(0, cursor.label());
                cursor = currentTrace.calls.get(cursor.parentCallId);
            }
            if (!frameModel.isEmpty()) frameList.setSelectedIndex(0);
            else status.setText(sourceResolver.navigate(call, -1));
        }

        private void selectFrame(FrameSnapshot frame) {
            if (frame == null || currentCall == null) return;
            variableModel.clear();
            for (CapturedValue value : frame.variables) variableModel.addElement(value);
            stackModel.clear();
            for (Long callId : frame.stack) {
                CallNode call = currentTrace.calls.get(callId);
                if (call != null) stackModel.addElement(call.label());
            }
            status.setText(sourceResolver.navigate(currentCall, frame.line));
        }

        private static String recordingDetails(RecordingSummary recording) throws IOException {
            StringBuilder text = new StringBuilder();
            Properties properties = recording.metadata;
            text.append(recording.method()).append(' ').append(recording.url()).append('\n');
            text.append("Started: ").append(properties.getProperty("started.at", "")).append('\n');
            text.append("Response: ").append(properties.getProperty("response.status", "")).append('\n');
            text.append("Duration: ").append(properties.getProperty("duration.nanos", "")).append(" ns\n");
            text.append("Events: ").append(properties.getProperty("trace.events", "0"));
            if (Boolean.parseBoolean(properties.getProperty("trace.truncated", "false"))) {
                text.append(" (truncated)");
            }
            text.append("\n\n");

            Path trace = recording.directory.resolve("trace.jsonl");
            if (!Files.isRegularFile(trace)) return text.toString();
            int count = 0;
            try (BufferedReader reader = Files.newBufferedReader(trace, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null && count < 5000) {
                    text.append(line).append('\n');
                    count++;
                }
                if (line != null) text.append("\n[viewer limited to first 5,000 events]");
            }
            return text.toString();
        }

        private void replay(boolean armFirst) {
            RecordingSummary selected = recordingList.getSelectedValue();
            if (selected == null) {
                showError("Select a recording first.");
                return;
            }
            String warning = "This sends " + selected.method() + " " + selected.url()
                + " again and may repeat database or external side effects.";
            if (Messages.showYesNoDialog(project, warning, "Replay Recorded Request",
                Messages.getWarningIcon()) != Messages.YES) return;
            if (!saveSettings()) return;

            status.setText(armFirst ? "Arming recorder and replaying..." : "Replaying...");
            runAsync(() -> {
                if (armFirst) new AgentControlClient(settings.data()).arm();
                return RequestReplayer.replay(selected, settings.data().replayBaseUrl);
            }, result -> {
                details.setText(result);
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
                    SwingUtilities.invokeLater(() -> success.accept(result));
                } catch (Exception exception) {
                    SwingUtilities.invokeLater(() -> failure.accept(exception));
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
