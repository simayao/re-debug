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
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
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
        private final JPanel root = new JPanel(new BorderLayout());
        private final JCheckBox enabled = new JCheckBox("Inject recorder into Java run/debug configurations");
        private final JTextField output = new JTextField();
        private final JTextField packages = new JTextField();
        private final JTextField baseUrl = new JTextField();
        private final JTextField port = new JTextField();
        private final JTextField asyncWait = new JTextField();
        private final JTextField requestMethod = new JTextField();
        private final JTextField requestPath = new JTextField();
        private final JTextField requestHeader = new JTextField();
        private final JTextField requestHeaderValue = new JTextField();
        private final JTextField historicalSourceRoot = new JTextField();
        private final JCheckBox automaticPort = new JCheckBox("Automatic control port");
        private final JComboBox<AgentEndpoint> processes = new JComboBox<>();
        private final JTextField redactedFields = new JTextField();
        private final JCheckBox redactJdbc = new JCheckBox("Redact JDBC parameter values");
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
        private final JTabbedPane workspace = new JTabbedPane();
        private final com.intellij.ui.components.JBTextField search = new com.intellij.ui.components.JBTextField();
        private final JLabel recordingCount = ReDebugUi.hint("Local recordings");
        private final JLabel emptyTitle = new JLabel("No recordings yet");
        private final JLabel emptyHelp = ReDebugUi.hint("Enable the recorder in Settings, then start your application.");
        private final CardLayout listCards = new CardLayout();
        private final JPanel listBody = new JPanel(listCards);
        private final JButton nativeDebug = new JButton("Open in IDEA Debugger");
        private List<RecordingSummary> allRecordings = List.of();

        ReDebugPanel(Project project) {
            this.project = project;
            this.sourceResolver = new SourceResolver(project);
            this.settings = RecorderSettings.getInstance(project);
            this.history = new HistoryDebugPanel(sourceResolver, graph::select);
            root.putClientProperty(OpenNativeHistoryAction.CALLBACK, (Runnable) this::openNativeHistory);
            root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            workspace.addTab("Recordings", createRecordings());
            workspace.addTab("Settings", createSettings());
            root.add(workspace, BorderLayout.CENTER);
            root.add(createStatusBar(), BorderLayout.SOUTH);
            nativeDebug.setEnabled(false);
            nativeDebug.addActionListener(event -> openNativeHistory());
            status.addPropertyChangeListener("text", event -> status.setToolTipText(status.getText()));
            loadSettings();
            graph.setSelectionListener(history::selectCall);
        }

        JPanel component() { return root; }
        HistoryDebugPanel history() { return history; }
        @Override public void close() { closed = true; refreshVersion++; history.close(); }

        private JPanel createSettings() {
            JTabbedPane groups = new JTabbedPane();
            JPanel capture = form();
            addSetting(capture, "Recorder", enabled, "Applies to Java Run and Debug configurations after restarting the application.");
            JPanel directory = new JPanel(new BorderLayout(6, 0));
            directory.add(output, BorderLayout.CENTER); directory.add(browseButton(), BorderLayout.EAST);
            addSetting(capture, "Recordings directory", directory, "Local recordings and process discovery files.");
            output.getAccessibleContext().setAccessibleName("Recordings directory");
            addSetting(capture, "Application packages", packages, "Comma-separated package prefixes to capture.");
            addSetting(capture, "Stack capture", stackMode, "Trace records instrumented calls; full also captures JVM stacks.");
            addSetting(capture, "Async wait (ms)", asyncWait, "Wait for asynchronous work after the request completes.");
            addSetting(capture, "Historical source root", historicalSourceRoot, "Optional checkout matching the recorded source fingerprints.");
            groups.addTab("Capture", ReDebugUi.scroll(capture));

            JPanel connection = form();
            addSetting(connection, "Process connection", automaticPort, "Automatically allocate a control port for each application process.");
            addSetting(connection, "Control port", port, "Manual control port, or the port of the selected discovered process.");
            addSetting(connection, "Replay base URL", baseUrl, "Optional destination override for online request replay.");
            addSetting(connection, "Record method", requestMethod, "Empty matches any HTTP method.");
            addSetting(connection, "Record path", requestPath, "Exact URI path without a query, for example /orders.");
            addSetting(connection, "Match header", requestHeader, "Optional header name; provide its matching value below.");
            addSetting(connection, "Header value", requestHeaderValue, "Header name and value must be supplied together.");
            groups.addTab("Connection & filters", ReDebugUi.scroll(connection));

            JPanel privacy = form();
            addSetting(privacy, "Additional sensitive names", redactedFields, "Comma-separated names for headers, query, JSON and object fields.");
            addSetting(privacy, "SQL parameters", redactJdbc, "SQL text and result values are retained.");
            groups.addTab("Privacy", ReDebugUi.scroll(privacy));
            JPanel footer = new JPanel(new BorderLayout(8, 4));
            footer.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            JButton save = new JButton("Save settings");
            save.addActionListener(event -> saveSettings());
            footer.add(ReDebugUi.hint("Restart the application to apply recorder changes."), BorderLayout.CENTER);
            footer.add(save, BorderLayout.EAST);
            JPanel panel = new JPanel(new BorderLayout());
            panel.add(groups, BorderLayout.CENTER); panel.add(footer, BorderLayout.SOUTH);
            return panel;
        }

        private static JPanel form() {
            JPanel fields = new JPanel(new GridBagLayout());
            fields.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            return fields;
        }

        private static void addSetting(JPanel panel, String label, javax.swing.JComponent field, String help) {
            // Stacked labels keep the form usable in a narrow docked tool window.
            int row = panel.getComponentCount();
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0; c.gridy = row; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
            c.anchor = GridBagConstraints.NORTHWEST; c.insets = new Insets(8, 0, 4, 0);
            panel.add(ReDebugUi.label(label, field), c);
            c.gridy++; c.insets = new Insets(0, 0, 3, 0);
            field.setToolTipText(help);
            if (field instanceof JTextField text) text.setColumns(18);
            panel.add(field, c);
            c.gridy++; c.insets = new Insets(0, 0, 8, 0);
            JLabel hint = ReDebugUi.hint(help);
            hint.setMinimumSize(new Dimension(0, hint.getPreferredSize().height));
            panel.add(hint, c);
            // Assign spare vertical space to the final row instead of stretching fields.
            for (java.awt.Component child : panel.getComponents()) {
                GridBagConstraints existing = ((GridBagLayout) panel.getLayout()).getConstraints(child);
                existing.weighty = child == hint ? 1 : 0;
                ((GridBagLayout) panel.getLayout()).setConstraints(child, existing);
            }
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

        private JPanel createRecordings() {
            recordingList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            recordingList.setCellRenderer(new RecordingListCellRenderer());
            recordingList.setFixedCellHeight(64);
            recordingList.setFixedCellWidth(230);
            recordingList.getAccessibleContext().setAccessibleName("Local recordings");
            recordingList.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) showSelected(); });
            search.getEmptyText().setText("Search recordings…");
            search.setToolTipText("Filter local recordings by method, URL, date or recording ID");
            search.getAccessibleContext().setAccessibleName("Search recordings");
            search.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent event) { filterRecordings(); }
                public void removeUpdate(DocumentEvent event) { filterRecordings(); }
                public void changedUpdate(DocumentEvent event) { filterRecordings(); }
            });
            JPanel libraryHeader = new JPanel(new BorderLayout(0, 6));
            libraryHeader.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
            libraryHeader.add(recordingCount, BorderLayout.NORTH); libraryHeader.add(search, BorderLayout.CENTER);
            listBody.add(ReDebugUi.scroll(recordingList), "list");
            JPanel empty = new JPanel(new java.awt.GridBagLayout());
            JPanel message = new JPanel(); message.setLayout(new javax.swing.BoxLayout(message, javax.swing.BoxLayout.Y_AXIS));
            message.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            emptyTitle.setFont(emptyTitle.getFont().deriveFont(java.awt.Font.BOLD));
            message.add(emptyTitle); message.add(javax.swing.Box.createVerticalStrut(8)); message.add(emptyHelp);
            empty.add(message); listBody.add(empty, "empty");
            JPanel library = new JPanel(new BorderLayout());
            library.add(libraryHeader, BorderLayout.NORTH); library.add(listBody, BorderLayout.CENTER);
            library.setMinimumSize(new Dimension(150, 95));

            ReDebugUi.readOnly(details); ReDebugUi.readOnly(replayResult);
            details.setLineWrap(true); details.setWrapStyleWord(true);
            inspector.addTab("History", history);
            JPanel graphPage = new JPanel(new BorderLayout());
            JPanel graphActions = ReDebugUi.row();
            JButton fitGraph = new JButton("Fit graph"); fitGraph.addActionListener(event -> graph.fit());
            graphActions.add(fitGraph); graphActions.add(ReDebugUi.hint("Drag to pan · Scroll to zoom · Double-click to collapse"));
            graphPage.add(graphActions, BorderLayout.NORTH); graphPage.add(ReDebugUi.scroll(graph), BorderLayout.CENTER);
            inspector.addTab("Call graph", graphPage);
            inspector.addTab("Request details", ReDebugUi.scroll(details));
            createOnline(); inspector.addTab("Online operations", online);
            inspector.setMinimumSize(new Dimension(230, 160));
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, library, inspector);
            split.setBorder(BorderFactory.createEmptyBorder()); split.setResizeWeight(0.27);
            split.setDividerLocation(250);
            split.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent event) {
                    int orientation = split.getWidth() < 900 ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT;
                    if (orientation != split.getOrientation()) {
                        split.setOrientation(orientation);
                        split.setResizeWeight(orientation == JSplitPane.VERTICAL_SPLIT ? 0 : 0.27);
                        split.setDividerLocation(orientation == JSplitPane.VERTICAL_SPLIT ? 150 : 250);
                    }
                }
            });
            JPanel header = ReDebugUi.row();
            JButton refresh = new JButton("Refresh local recordings"); refresh.addActionListener(event -> refresh());
            header.add(refresh); header.add(nativeDebug);
            JPanel panel = new JPanel(new BorderLayout(0, 4));
            panel.add(header, BorderLayout.NORTH); panel.add(split, BorderLayout.CENTER);
            return panel;
        }

        private void createOnline() {
            JPanel header = ReDebugUi.stack();
            header.setBorder(BorderFactory.createEmptyBorder(8, 6, 6, 6));
            JPanel processSelection = new JPanel(new BorderLayout(6, 4));
            processes.setMinimumSize(new Dimension(100, processes.getPreferredSize().height));
            processes.getAccessibleContext().setAccessibleName("Target process");
            processSelection.add(ReDebugUi.label("Target process", processes), BorderLayout.NORTH);
            processSelection.add(processes, BorderLayout.CENTER);
            JButton discover = new JButton("Discover processes");
            discover.addActionListener(event -> discoverProcesses()); processSelection.add(discover, BorderLayout.SOUTH);
            header.add(processSelection);
            processes.addActionListener(event -> {
                AgentEndpoint endpoint = (AgentEndpoint) processes.getSelectedItem();
                if (endpoint == null) return;
                settings.data().controlPort = endpoint.port(); settings.data().selectedAgentInstance = endpoint.instance();
                port.setText(Integer.toString(endpoint.port()));
                status.setText("Selected " + endpoint + "; Check Agent to verify connection");
            });
            JPanel recordingActions = ReDebugUi.row();
            JButton arm = new JButton("Record next request"), stop = new JButton("Stop recording"), check = new JButton("Check Agent");
            arm.addActionListener(event -> control("arm")); stop.addActionListener(event -> control("disarm"));
            check.addActionListener(event -> { if (onlineActive() && saveSettings()) updateAgentStatus(); });
            recordingActions.add(check); recordingActions.add(arm); recordingActions.add(stop);
            header.add(recordingActions);
            JPanel replayActions = ReDebugUi.row();
            JButton resend = new JButton("Resend HTTP request"), recordResend = new JButton("Record + resend HTTP request");
            resend.addActionListener(event -> replay(false)); recordResend.addActionListener(event -> replay(true));
            replayActions.add(resend); replayActions.add(recordResend); header.add(replayActions);
            header.add(ReDebugUi.hint("Replay sends a real request and may change application data."));
            replayResult.setText("Select a target process to check the Agent.\nSelect a recording to resend its HTTP request.");
            online.add(header, BorderLayout.NORTH); online.add(ReDebugUi.scroll(replayResult), BorderLayout.CENTER);
        }

        private JPanel createStatusBar() {
            JPanel panel = new JPanel(new BorderLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 4, 8));
            status.setMinimumSize(new Dimension(0, status.getPreferredSize().height));
            panel.add(status, BorderLayout.CENTER);
            return panel;
        }

        private void filterRecordings() {
            RecordingSummary selected = recordingList.getSelectedValue();
            String query = search.getText().trim().toLowerCase(java.util.Locale.ROOT);
            recordings.clear();
            int selectedIndex = -1;
            for (RecordingSummary summary : allRecordings) {
                if (!query.isEmpty() && !(summary + " " + summary.directory.getFileName()).toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
                if (selected != null && selected.directory.equals(summary.directory)) selectedIndex = recordings.size();
                recordings.addElement(summary);
            }
            recordingCount.setText(query.isEmpty() ? allRecordings.size() + " local recordings" : recordings.size() + " of " + allRecordings.size() + " recordings");
            listCards.show(listBody, recordings.isEmpty() ? "empty" : "list");
            emptyTitle.setText(query.isEmpty() ? "No recordings yet" : "No matching recordings");
            emptyHelp.setText(query.isEmpty() ? "Enable the recorder in Settings, then start your application." : "Try a different method, URL, date or recording ID.");
            if (!recordings.isEmpty()) recordingList.setSelectedIndex(selectedIndex < 0 ? 0 : selectedIndex);
        }

        private void openNativeHistory() {
            sourceResolver.clear();
            if (history.session() != null) NativeHistoryDebugger.open(project, history.session());
        }

        private boolean onlineActive() { return workspace.getSelectedIndex() == 0 && inspector.getSelectedComponent() == online; }

        private void loadSettings() {
            RecorderSettings.Data data = settings.data();
            enabled.setSelected(data.enabled);
            output.setText(data.outputDirectory);
            packages.setText(data.includePackages);
            baseUrl.setText(data.replayBaseUrl);
            port.setText(Integer.toString(data.controlPort));
            asyncWait.setText(Long.toString(data.asyncWaitMillis));
            stackMode.setSelectedItem(data.stackMode);
            requestMethod.setText(data.requestMethod); requestPath.setText(data.requestPath);
            requestHeader.setText(data.requestHeader); requestHeaderValue.setText(data.requestHeaderValue);
            historicalSourceRoot.setText(data.historicalSourceRoot);
            automaticPort.setSelected(data.automaticControlPort);
            redactedFields.setText(data.redactedFields); redactJdbc.setSelected(data.redactJdbcParameters);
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
                if (!historicalSourceRoot.getText().trim().isEmpty()
                    && !Files.isDirectory(Paths.get(historicalSourceRoot.getText().trim())))
                    throw new IllegalArgumentException("Historical source root must be an existing checkout directory.");
                if (!baseUrl.getText().trim().isEmpty()) RequestReplayer.validateBaseUrl(baseUrl.getText().trim());
                String method = requestMethod.getText().trim(), path = requestPath.getText().trim();
                String header = requestHeader.getText().trim(), value = requestHeaderValue.getText().trim();
                if (!method.isEmpty() && !method.matches("[A-Za-z]+")) throw new IllegalArgumentException("Invalid record method.");
                if (!path.isEmpty() && (!path.startsWith("/") || path.contains("?") || path.contains("#")))
                    throw new IllegalArgumentException("Record path must start with / and exclude query and fragment.");
                if (header.isEmpty() != value.isEmpty()) throw new IllegalArgumentException("Match header name and value are both required.");
                if (!header.isEmpty() && !header.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) throw new IllegalArgumentException("Invalid match header name.");
                for (String item : new String[]{method, path, header, value})
                    if (item.length() > 4096 || item.contains("\r") || item.contains("\n")) throw new IllegalArgumentException("Invalid request filter.");
            } catch (IllegalArgumentException exception) {
                showError(exception.getMessage());
                return false;
            }
            if (data.controlPort != controlPort) data.selectedAgentInstance = "";
            data.controlPort = controlPort;
            data.automaticControlPort = automaticPort.isSelected();
            data.redactedFields = redactedFields.getText().trim(); data.redactJdbcParameters = redactJdbc.isSelected();
            data.asyncWaitMillis = asyncWaitMillis;
            data.enabled = enabled.isSelected();
            data.outputDirectory = output.getText().trim();
            data.includePackages = packages.getText().trim();
            data.replayBaseUrl = baseUrl.getText().trim();
            data.stackMode = String.valueOf(stackMode.getSelectedItem());
            data.requestMethod = requestMethod.getText().trim(); data.requestPath = requestPath.getText().trim();
            data.requestHeader = requestHeader.getText().trim(); data.requestHeaderValue = requestHeaderValue.getText().trim();
            data.historicalSourceRoot = historicalSourceRoot.getText().trim();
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

        private void discoverProcesses() {
            if (!onlineActive() || !saveSettings()) return;
            final Path directory = settings.outputDirectoryPath();
            runAsync(() -> AgentEndpoint.discover(directory), endpoints -> {
                String selected = settings.data().selectedAgentInstance;
                processes.removeAllItems();
                for (AgentEndpoint endpoint : endpoints) processes.addItem(endpoint);
                for (AgentEndpoint endpoint : endpoints) if (endpoint.instance().equals(selected)) processes.setSelectedItem(endpoint);
                if (endpoints.isEmpty()) {
                    settings.data().selectedAgentInstance = "";
                    status.setText("No active processes found. Start the application with the updated Agent.");
                }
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
                allRecordings = summaries;
                filterRecordings();
                if (selected != null) {
                    for (int i = 0; i < recordings.size(); i++) {
                        if (recordings.get(i).directory.equals(selected.directory)) { recordingList.setSelectedIndex(i); break; }
                    }
                }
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
                exception -> status.setText("Agent unavailable: " + (exception.getMessage() == null
                    ? client.connectionHelp() : exception.getMessage())));
        }

        private void showSelected() {
            RecordingSummary selected = recordingList.getSelectedValue();
            nativeDebug.setEnabled(false);
            history.reset();
            graph.setTrace(new RequestTrace(null, 2, java.util.Collections.emptyMap(), java.util.Collections.emptyMap()));
            details.setText("");
            if (selected == null) return;
            history.open(selected.directory, trace -> {
                nativeDebug.setEnabled(true);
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
                String requestId = armFirst ? java.util.UUID.randomUUID().toString() : "";
                AgentControlClient client = new AgentControlClient(settings.data());
                if (armFirst) client.arm(selected.method(), target.getRawPath(), "X-ReDebug-Request-ID", requestId);
                try { return RequestReplayer.replay(selected, replayBase, requestId); }
                catch (Exception failure) {
                    if (armFirst) try { client.disarm(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
            }, result -> {
                replayResult.setText(selected.method() + " " + target + "\n\n" + result);
                replayResult.setCaretPosition(0);
                inspector.setSelectedComponent(online);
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
