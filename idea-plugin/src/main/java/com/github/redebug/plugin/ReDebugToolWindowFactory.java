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
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.DefaultListCellRenderer;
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
import java.awt.Component;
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
        private final JComboBox<ReDebugBundle.Language> language = new JComboBox<>(ReDebugBundle.Language.values());
        private final JCheckBox enabled = ReDebugBundle.checkBox("Inject recorder into Java run/debug configurations");
        private final JTextField output = new JTextField();
        private final JTextField packages = new JTextField();
        private final JTextField excludedPackages = new JTextField();
        private final RecordingLimitsPanel recordingLimits = new RecordingLimitsPanel();
        private final LaunchScopePanel launchScopes = new LaunchScopePanel();
        private final JTextField baseUrl = new JTextField();
        private final JTextField port = new JTextField();
        private final JTextField asyncWait = new JTextField();
        private final JTextField concurrency = new JTextField();
        private final JTextField requestMethod = new JTextField();
        private final JTextField requestPath = new JTextField();
        private final JTextField requestHeader = new JTextField();
        private final JTextField requestHeaderValue = new JTextField();
        private final JTextField historicalSourceRoot = new JTextField();
        private final JCheckBox automaticPort = ReDebugBundle.checkBox("Automatic control port");
        private ServiceMonitorPanel services;
        private final JTextField redactedFields = new JTextField();
        private final JCheckBox redactJdbc = ReDebugBundle.checkBox("Redact JDBC parameter values");
        private final JComboBox<String> startupMode = new JComboBox<>(new String[]{"eager", "lazy"});
        private final JComboBox<String> stackMode = new JComboBox<String>(new String[]{"trace", "full"});
        private final JLabel status = ReDebugBundle.label("Offline history browser");
        private final DefaultListModel<RecordingSummary> recordings = new DefaultListModel<RecordingSummary>();
        private final JList<RecordingSummary> recordingList = new JList<RecordingSummary>(recordings);
        private final JTextArea details = new JTextArea();
        private final JTextArea replayResult = new JTextArea();
        private final CallGraphCanvas graph = new CallGraphCanvas();
        private final HistoryDebugPanel history;
        private final TraceInsightsPanel insights;
        private long analysisVersion;
        private final JPanel online = new JPanel(new BorderLayout());
        private long refreshVersion;
        private boolean closed;
        private final JTabbedPane inspector = new JTabbedPane();
        private final SourceResolver sourceResolver;
        private final JTabbedPane workspace = new JTabbedPane();
        private final com.intellij.ui.components.JBTextField search = new com.intellij.ui.components.JBTextField();
        private final JLabel recordingCount = ReDebugUi.hint("Local recordings");
        private final JLabel emptyTitle = ReDebugBundle.label("No recordings yet");
        private final JLabel emptyHelp = ReDebugUi.hint("Enable the recorder in Settings, then start your application.");
        private final CardLayout listCards = new CardLayout();
        private final JPanel listBody = new JPanel(listCards);
        private final JButton nativeDebug = ReDebugBundle.button("Open in IDEA Debugger");
        private List<RecordingSummary> allRecordings = List.of();

        ReDebugPanel(Project project) {
            this.project = project;
            this.sourceResolver = new SourceResolver(project);
            this.settings = RecorderSettings.getInstance(project);
            this.history = new HistoryDebugPanel(sourceResolver, graph::select);
            this.insights = new TraceInsightsPanel(call -> { history.selectCall(call); inspector.setSelectedIndex(0); });
            root.putClientProperty(OpenNativeHistoryAction.CALLBACK, (Runnable) this::openNativeHistory);
            root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            ReDebugBundle.tab(workspace, "Recordings", createRecordings());
            ReDebugBundle.tab(workspace, "Settings", createSettings());
            ReDebugBundle.tab(workspace, "Getting started", createGettingStarted());
            JPanel languageBar = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 2));
            languageBar.add(ReDebugUi.label("Interface language", language));
            language.putClientProperty("redebug.i18n.language", true);
            language.setSelectedItem(ReDebugBundle.language());
            language.getAccessibleContext().setAccessibleName("中文 / English");
            languageBar.add(language); root.add(languageBar, BorderLayout.NORTH);
            language.addActionListener(event -> { if (language.getSelectedItem() != ReDebugBundle.language()) ReDebugBundle.language((ReDebugBundle.Language) language.getSelectedItem()); });
            startupMode.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                    super.getListCellRendererComponent(list, value, index, selected, focus);
                    setText(ReDebugBundle.message("lazy".equals(value) ? "Lazy (prepare before recording)" : "Eager (enhance at startup)")); return this;
                }
            });
            stackMode.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                    super.getListCellRendererComponent(list, value, index, selected, focus);
                    setText(ReDebugBundle.message("full".equals(value) ? "Full JVM stacks" : "Instrumented calls")); return this;
                }
            });
            root.add(workspace, BorderLayout.CENTER);
            root.add(createStatusBar(), BorderLayout.SOUTH);
            nativeDebug.setEnabled(false);
            nativeDebug.addActionListener(event -> openNativeHistory());
            status.addPropertyChangeListener("text", event -> status.setToolTipText(status.getText()));
            loadSettings();
            ReDebugBundle.register(root);
            graph.setSelectionListener(history::selectCall);
            workspace.addChangeListener(event -> updateMonitorActivity());
            inspector.addChangeListener(event -> updateMonitorActivity());
            root.addHierarchyListener(event -> {
                if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0) updateMonitorActivity();
            });
        }

        JPanel component() { return root; }
        HistoryDebugPanel history() { return history; }
        @Override public void close() { ReDebugBundle.unregister(root); closed = true; refreshVersion++; history.close(); graph.close(); insights.close(); if (services != null) services.close(); }

        private JPanel createSettings() {
            JTabbedPane groups = new JTabbedPane();
            JPanel capture = form();
            addSetting(capture, "Recorder", enabled, "Applies to Java Run and Debug configurations after restarting the application.");
            JPanel directory = new JPanel(new BorderLayout(6, 0));
            directory.add(output, BorderLayout.CENTER); directory.add(browseButton(), BorderLayout.EAST);
            addSetting(capture, "Recordings directory", directory, "Local recordings and process discovery files.");
            ReDebugBundle.accessible(output, "Recordings directory");
            addSetting(capture, "Application packages", packages, "Comma-separated package prefixes to capture.");
            addSetting(capture, "Excluded packages", excludedPackages, "Comma-separated package prefixes to leave uninstrumented.");
            addSetting(capture, "Startup instrumentation", startupMode, "Lazy defers enhancement until Prepare or Record; eager enhances classes as they load.");
            addSetting(capture, "Stack capture", stackMode, "Trace records instrumented calls; full also captures JVM stacks.");
            addSetting(capture, "Concurrent recordings", concurrency, "Active and queued recordings limit; requests wait for capacity when full.");
            addSetting(capture, "Async wait (ms)", asyncWait, "Wait for asynchronous work after the request completes.");
            addSetting(capture, "Historical source root", historicalSourceRoot, "Optional checkout matching the recorded source fingerprints.");
            ReDebugBundle.tab(groups, "Capture", ReDebugUi.scroll(capture));
            ReDebugBundle.tab(groups, "Recording limits", ReDebugUi.scroll(recordingLimits));

            JPanel connection = form();
            addSetting(connection, "Process connection", automaticPort, "Automatically allocate a control port for each application process.");
            addSetting(connection, "Control port", port, "Manual control port, or the port of the selected discovered process.");
            addSetting(connection, "Replay base URL", baseUrl, "Optional destination override for online request replay.");
            addSetting(connection, "Record method", requestMethod, "Empty matches any HTTP method.");
            addSetting(connection, "Record path", requestPath, "Exact URI path without a query, for example /orders.");
            addSetting(connection, "Match header", requestHeader, "Optional header name; provide its matching value below.");
            addSetting(connection, "Header value", requestHeaderValue, "Header name and value must be supplied together.");
            ReDebugBundle.tab(groups, "Connection & filters", ReDebugUi.scroll(connection));

            JPanel privacy = form();
            addSetting(privacy, "Additional sensitive names", redactedFields, "Comma-separated names for headers, query, JSON and object fields.");
            addSetting(privacy, "SQL parameters", redactJdbc, "SQL text and result values are retained.");
            ReDebugBundle.tab(groups, "Privacy", ReDebugUi.scroll(privacy));
            ReDebugBundle.tab(groups, "Launch overrides", launchScopes);
            JPanel footer = new JPanel(new BorderLayout(8, 4));
            footer.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            JButton save = ReDebugBundle.button("Save settings");
            save.addActionListener(event -> saveSettings());
            footer.add(ReDebugUi.hint("Restart the application to apply recorder changes."), BorderLayout.CENTER);
            footer.add(save, BorderLayout.EAST);
            JPanel panel = new JPanel(new BorderLayout());
            panel.add(groups, BorderLayout.CENTER); panel.add(footer, BorderLayout.SOUTH);
            return panel;
        }

        private JPanel createGettingStarted() {
            JPanel content = new JPanel();
            content.setLayout(new javax.swing.BoxLayout(content, javax.swing.BoxLayout.Y_AXIS));
            content.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
            JLabel title = ReDebugBundle.label("Record a request and inspect it offline");
            title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, title.getFont().getSize2D() + 3f));
            content.add(title);
            content.add(Box.createVerticalStrut(12));
            content.add(ReDebugUi.hint("1. Configure the Java packages to capture and enable the recorder."));
            content.add(Box.createVerticalStrut(8));
            content.add(ReDebugUi.hint("2. Save settings, then restart the target application from IDEA."));
            content.add(Box.createVerticalStrut(8));
            content.add(ReDebugUi.hint("3. Open Online operations, discover the process, and record a request."));
            content.add(Box.createVerticalStrut(8));
            content.add(ReDebugUi.hint("4. Refresh local recordings to browse the captured call timeline and variables."));
            content.add(Box.createVerticalStrut(16));
            JPanel actions = ReDebugUi.row();
            JButton settingsButton = ReDebugBundle.button("Configure capture");
            settingsButton.addActionListener(event -> workspace.setSelectedIndex(1));
            JButton onlineButton = ReDebugBundle.button("Open online operations");
            onlineButton.addActionListener(event -> { workspace.setSelectedIndex(0); inspector.setSelectedIndex(4); });
            JButton recordingsButton = ReDebugBundle.button("Open recordings");
            recordingsButton.addActionListener(event -> { workspace.setSelectedIndex(0); refresh(); });
            actions.add(settingsButton); actions.add(onlineButton); actions.add(recordingsButton);
            content.add(actions);
            content.add(Box.createVerticalStrut(14));
            content.add(ReDebugUi.hint("ReDebug records request-time observations; it does not restore JVM, database, or external service state."));
            JPanel page = new JPanel(new BorderLayout());
            page.add(ReDebugUi.scroll(content), BorderLayout.NORTH);
            return page;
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
            ReDebugBundle.tooltip(field, help);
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
            JButton button = ReDebugBundle.button("Browse");
            button.addActionListener(event -> {
                JFileChooser chooser = new JFileChooser(output.getText());
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (chooser.showOpenDialog(root) == JFileChooser.APPROVE_OPTION) {
                    ReDebugBundle.raw(output, chooser.getSelectedFile().getAbsolutePath());
                }
            });
            return button;
        }

        private JPanel createRecordings() {
            recordingList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            recordingList.setCellRenderer(new RecordingListCellRenderer());
            recordingList.setFixedCellHeight(64);
            recordingList.setFixedCellWidth(230);
            ReDebugBundle.accessible(recordingList, "Local recordings");
            recordingList.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) showSelected(); });
            ReDebugBundle.placeholder(search, "Search recordings…");
            ReDebugBundle.tooltip(search, "Filter local recordings by method, URL, date or recording ID");
            ReDebugBundle.accessible(search, "Search recordings");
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
            ReDebugBundle.tab(inspector, "History", history);
            JPanel graphPage = new JPanel(new BorderLayout());
            JPanel graphActions = ReDebugUi.row();
            JButton fitGraph = ReDebugBundle.button("Fit graph"); fitGraph.addActionListener(event -> graph.fit());
            graphActions.add(fitGraph); graphActions.add(ReDebugUi.hint("Drag to pan · Scroll to zoom · Double-click to collapse"));
            graphPage.add(graphActions, BorderLayout.NORTH); graphPage.add(ReDebugUi.scroll(graph), BorderLayout.CENTER);
            ReDebugBundle.tab(inspector, "Call graph", graphPage);
            ReDebugBundle.tab(inspector, "Request details", ReDebugUi.scroll(details));
            ReDebugBundle.tab(inspector, "Analysis", insights);
            createOnline(); ReDebugBundle.tab(inspector, "Online operations", online);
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
            JButton refresh = ReDebugBundle.button("Refresh local recordings"); refresh.addActionListener(event -> refresh());
            JButton pin = ReDebugBundle.button("Pin recordings"), unpin = ReDebugBundle.button("Unpin recordings");
            JButton delete = ReDebugBundle.button("Delete recordings");
            pin.addActionListener(event -> pinSelected(true)); unpin.addActionListener(event -> pinSelected(false));
            delete.addActionListener(event -> deleteSelected());
            JButton compare = ReDebugBundle.button("Compare recordings"); compare.addActionListener(event -> compareSelected());
            JButton related = ReDebugBundle.button("Related service recordings"); related.addActionListener(event -> {
                RecordingSummary selected = recordingList.getSelectedValue();
                if (selected != null && !selected.correlationId().isEmpty()) search.setText(selected.correlationId());
                else showError(ReDebugBundle.message("No captured trace or correlation ID is available."));
            });
            header.add(refresh); header.add(nativeDebug); header.add(pin); header.add(unpin); header.add(delete); header.add(compare); header.add(related);
            JButton diagnostics = ReDebugBundle.button("Export diagnostics");
            diagnostics.addActionListener(event -> exportDiagnostics()); header.add(diagnostics);
            JPanel panel = new JPanel(new BorderLayout(0, 4));
            panel.add(header, BorderLayout.NORTH); panel.add(split, BorderLayout.CENTER);
            return panel;
        }

        private void createOnline() {
            services = new ServiceMonitorPanel(settings::outputDirectoryPath, settings::data, this::saveSettings, value -> ReDebugBundle.content(status, value));
            online.add(services, BorderLayout.CENTER);
            JPanel footer = new JPanel(new BorderLayout());
            JPanel replayActions = ReDebugUi.row();
            JButton resend = ReDebugBundle.button("Resend HTTP request"), recordResend = ReDebugBundle.button("Record + resend HTTP request");
            resend.addActionListener(event -> replay(false)); recordResend.addActionListener(event -> replay(true));
            replayActions.add(resend); replayActions.add(recordResend);
            replayActions.add(ReDebugUi.hint("Replay sends a real request. Record + resend requires one selected service."));
            footer.add(replayActions, BorderLayout.NORTH);
            ReDebugBundle.text(replayResult, "Select a recording to resend its HTTP request.");
            JScrollPane result = ReDebugUi.scroll(replayResult); result.setPreferredSize(new Dimension(400, 75));
            footer.add(result, BorderLayout.CENTER); online.add(footer, BorderLayout.SOUTH);
        }

        private void updateMonitorActivity() {
            if (services != null) services.setActive(!closed && root.isShowing() && onlineActive());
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
            if (query.isEmpty()) ReDebugBundle.text(recordingCount, "%s local recordings", allRecordings.size());
            else ReDebugBundle.text(recordingCount, "%s of %s recordings", recordings.size(), allRecordings.size());
            listCards.show(listBody, recordings.isEmpty() ? "empty" : "list");
            ReDebugBundle.text(emptyTitle, query.isEmpty() ? "No recordings yet" : "No matching recordings");
            ReDebugBundle.text(emptyHelp, query.isEmpty() ? "Enable the recorder in Settings, then start your application." : "Try a different method, URL, date or recording ID.");
            if (!recordings.isEmpty()) recordingList.setSelectedIndex(selectedIndex < 0 ? 0 : selectedIndex);
        }

        private void openNativeHistory() {
            sourceResolver.clear();
            if (history.session() != null) NativeHistoryDebugger.open(project, history.session());
        }

        private boolean onlineActive() { return workspace.getSelectedIndex() == 0 && inspector.getSelectedComponent() == online; }

        private void loadSettings() {
            RecorderSettings.Data data = settings.data();
            recordingLimits.load(data);
            enabled.setSelected(data.enabled);
            ReDebugBundle.raw(output, data.outputDirectory);
            ReDebugBundle.raw(packages, data.includePackages);
            ReDebugBundle.raw(excludedPackages, data.excludePackages); launchScopes.load(data.launchScopes);
            ReDebugBundle.raw(baseUrl, data.replayBaseUrl);
            ReDebugBundle.raw(port, Integer.toString(data.controlPort));
            ReDebugBundle.raw(concurrency, Integer.toString(data.maxConcurrentRecordings));
            ReDebugBundle.raw(asyncWait, Long.toString(data.asyncWaitMillis));
            stackMode.setSelectedItem(data.stackMode);
            startupMode.setSelectedItem(data.startupMode);
            ReDebugBundle.raw(requestMethod, data.requestMethod); ReDebugBundle.raw(requestPath, data.requestPath);
            ReDebugBundle.raw(requestHeader, data.requestHeader); ReDebugBundle.raw(requestHeaderValue, data.requestHeaderValue);
            ReDebugBundle.raw(historicalSourceRoot, data.historicalSourceRoot);
            automaticPort.setSelected(data.automaticControlPort);
            ReDebugBundle.raw(redactedFields, data.redactedFields); redactJdbc.setSelected(data.redactJdbcParameters);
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
                showError(ReDebugBundle.message("Control port must be between 1 and 65535."));
                return false;
            }
            int maxConcurrentRecordings;
            try {
                maxConcurrentRecordings = Integer.parseInt(concurrency.getText().trim());
                if (maxConcurrentRecordings < 1 || maxConcurrentRecordings > 1024) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                showError(ReDebugBundle.message("Concurrent recordings must be between 1 and 1024.")); return false;
            }
            long asyncWaitMillis;
            try {
                asyncWaitMillis = Long.parseLong(asyncWait.getText().trim());
                if (asyncWaitMillis < 100 || asyncWaitMillis > 3_600_000) throw new NumberFormatException("wait out of range");
            } catch (NumberFormatException exception) {
                showError(ReDebugBundle.message("Async wait must be between 100 and 3600000 milliseconds."));
                return false;
            }
            try {
                if (output.getText().trim().isEmpty()) throw new IllegalArgumentException(ReDebugBundle.message("Recordings directory is required."));
                Paths.get(output.getText().trim());
                if (!historicalSourceRoot.getText().trim().isEmpty()
                    && !Files.isDirectory(Paths.get(historicalSourceRoot.getText().trim())))
                    throw new IllegalArgumentException(ReDebugBundle.message("Historical source root must be an existing checkout directory."));
                if (!baseUrl.getText().trim().isEmpty()) RequestReplayer.validateBaseUrl(baseUrl.getText().trim());
                String method = requestMethod.getText().trim(), path = requestPath.getText().trim();
                String header = requestHeader.getText().trim(), value = requestHeaderValue.getText().trim();
                if (!method.isEmpty() && !method.matches("[A-Za-z]+")) throw new IllegalArgumentException(ReDebugBundle.message("Invalid record method."));
                if (!path.isEmpty() && (!path.startsWith("/") || path.contains("?") || path.contains("#")))
                    throw new IllegalArgumentException(ReDebugBundle.message("Record path must start with / and exclude query and fragment."));
                if (header.isEmpty() != value.isEmpty()) throw new IllegalArgumentException(ReDebugBundle.message("Match header name and value are both required."));
                if (!header.isEmpty() && !header.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) throw new IllegalArgumentException(ReDebugBundle.message("Invalid match header name."));
                for (String item : new String[]{method, path, header, value})
                    if (item.length() > 4096 || item.contains("\r") || item.contains("\n")) throw new IllegalArgumentException(ReDebugBundle.message("Invalid request filter."));
            } catch (IllegalArgumentException exception) {
                showError(exception.getMessage());
                return false;
            }
            final java.util.List<RecorderSettings.LaunchScope> validatedLaunchScopes;
            try { validatedLaunchScopes = launchScopes.save(); }
            catch (IllegalArgumentException error) { showError(error.getMessage()); return false; }
            final RecordingLimitsPanel.Values limits;
            try { limits = recordingLimits.values(); }
            catch (IllegalArgumentException error) { showError(error.getMessage()); return false; }
            recordingLimits.apply(limits, data);
            if (data.controlPort != controlPort) data.selectedAgentInstance = "";
            data.controlPort = controlPort;
            data.automaticControlPort = automaticPort.isSelected();
            data.redactedFields = redactedFields.getText().trim(); data.redactJdbcParameters = redactJdbc.isSelected();
            data.maxConcurrentRecordings = maxConcurrentRecordings;
            data.asyncWaitMillis = asyncWaitMillis;
            data.launchScopes = validatedLaunchScopes;
            data.excludePackages = excludedPackages.getText().trim();
            data.enabled = enabled.isSelected();
            data.outputDirectory = output.getText().trim();
            data.includePackages = packages.getText().trim();
            data.replayBaseUrl = baseUrl.getText().trim();
            data.stackMode = String.valueOf(stackMode.getSelectedItem());
            data.startupMode = String.valueOf(startupMode.getSelectedItem());
            data.requestMethod = requestMethod.getText().trim(); data.requestPath = requestPath.getText().trim();
            data.requestHeader = requestHeader.getText().trim(); data.requestHeaderValue = requestHeaderValue.getText().trim();
            data.historicalSourceRoot = historicalSourceRoot.getText().trim();
            ReDebugBundle.text(status, "Settings saved. Restart the target application to apply Agent changes.");
            return true;
        }

        void refresh() {
            final Path directory;
            try {
                if (output.getText().trim().isEmpty()) throw new IllegalArgumentException(ReDebugBundle.message("Recordings directory is required."));
                directory = Paths.get(com.intellij.openapi.components.PathMacroManager.getInstance(project)
                    .expandPath(output.getText().trim())).toAbsolutePath();
            } catch (IllegalArgumentException exception) { showError(exception.getMessage()); return; }
            long version = ++refreshVersion;
            RecordingSummary selected = recordingList.getSelectedValue();
            ReDebugBundle.text(status, "Loading recordings...");
            runAsync(() -> loadRecordings(directory), summaries -> {
                if (version != refreshVersion) return;
                allRecordings = summaries;
                filterRecordings();
                if (selected != null) {
                    for (int i = 0; i < recordings.size(); i++) {
                        if (recordings.get(i).directory.equals(selected.directory)) { recordingList.setSelectedIndex(i); break; }
                    }
                }
                ReDebugBundle.text(status, "%s recording(s)", recordings.size());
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

        private List<Path> selectedDirectories() {
            return recordingList.getSelectedValuesList().stream().map(value -> value.directory).toList();
        }

        private void pinSelected(boolean pin) {
            List<Path> selected = selectedDirectories();
            if (selected.isEmpty()) return;
            runAsync(() -> { RecordingFiles.pin(selected, pin); return true; }, ignored -> refresh());
        }

        private void deleteSelected() {
            List<Path> selected = selectedDirectories();
            if (selected.isEmpty()) return;
            runAsync(() -> RecordingFiles.preview(selected), preview -> {
                String message = ReDebugBundle.message("Delete %s recording(s) and release approximately %s MiB?", preview.directories().size(),
                    String.format(java.util.Locale.ROOT, "%.2f", preview.bytes() / (1024d * 1024)));
                if (Messages.showYesNoDialog(project, message, ReDebugBundle.message("Delete recordings"),
                    Messages.getWarningIcon()) != Messages.YES) return;
                history.reset();
                runAsync(() -> { RecordingFiles.delete(preview); return true; }, ignored -> refresh());
            });
        }

        private void exportDiagnostics() {
            JFileChooser chooser = new JFileChooser(); chooser.setSelectedFile(new java.io.File("redebug-diagnostics.json"));
            if (chooser.showSaveDialog(root) != JFileChooser.APPROVE_OPTION) return;
            Path destination = chooser.getSelectedFile().toPath();
            RecorderSettings.Data captured = com.intellij.util.xmlb.XmlSerializer.deserialize(
                com.intellij.util.xmlb.XmlSerializer.serialize(settings.data()), RecorderSettings.Data.class);
            Path directory = settings.outputDirectoryPath();
            runAsync(() -> {
                List<com.google.gson.JsonObject> statuses = new ArrayList<>();
                for (AgentEndpoint endpoint : AgentEndpoint.discover(directory)) {
                    try { statuses.add(com.google.gson.JsonParser.parseString(new AgentControlClient(captured, endpoint).status()).getAsJsonObject()); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
                    catch (Exception failure) {
                        com.google.gson.JsonObject unavailable = new com.google.gson.JsonObject();
                        unavailable.addProperty("state", "unavailable"); statuses.add(unavailable);
                    }
                }
                Files.writeString(destination, DiagnosticsReport.create(captured, statuses), java.nio.file.StandardOpenOption.CREATE_NEW);
                return destination;
            }, saved -> ReDebugBundle.text(status, "Diagnostics exported to %s", saved));
        }

        private void compareSelected() {
            List<Path> selected = selectedDirectories();
            if (selected.size() != 2) { showError(ReDebugBundle.message("Select exactly two recordings to compare.")); return; }
            long token = ++analysisVersion;
            insights.comparison(ReDebugBundle.message("Loading recordings..."));
            inspector.setSelectedComponent(insights);
            runAsync(() -> RecordingAnalysis.compare(new RecordingRepository().open(selected.get(0)),
                new RecordingRepository().open(selected.get(1))), text -> { if (token == analysisVersion) insights.comparison(text); });
        }

        private void showSelected() {
            analysisVersion++;
            insights.setTrace(null);
            RecordingSummary selected = recordingList.getSelectedValue();
            nativeDebug.setEnabled(false);
            history.reset();
            graph.setTrace(new RequestTrace(null, 2, java.util.Collections.emptyMap(), java.util.Collections.emptyMap()));
            ReDebugBundle.raw(details, "");
            if (selected == null) return;
            history.open(selected.directory, trace -> {
                nativeDebug.setEnabled(true);
                graph.setTrace(trace);
                insights.setTrace(trace);
                ReDebugBundle.content(details, recordingHeader(selected, trace));
            });
        }

        private static ReDebugBundle.Text recordingHeader(RecordingSummary recording, RequestTrace trace) {
            List<Object> parts = new ArrayList<>(); parts.add(recording.method() + " " + recording.url());
            String[][] fields = {{"Service", "service.name"}, {"Module", "service.module"}, {"Main class", "service.main.class"},
                {"Correlation ID", "correlation.id"}, {"HTTP span ID", "httpTrace.spanId"}, {"Parent HTTP span ID", "httpTrace.parentSpanId"}, {"PID", "service.process.id"}, {"Agent instance", "service.instance.id"}, {"Schema", ""}, {"Calls", ""},
                {"Recorded at", "started.at"}, {"Response", "response.status"}, {"Duration (ns)", "duration.nanos"},
                {"Trace truncated", "trace.truncated"}, {"Truncation reason", "trace.truncation.reason"},
                {"Async rejected / cancelled / timed out / dropped", ""}, {"Request body truncated", "request.body.truncated"}};
            for (String[] field : fields) {
                parts.add("\n"); parts.add(ReDebugBundle.term(field[0])); parts.add(": ");
                parts.add(switch (field[0]) {
                    case "Service" -> recording.metadata.getProperty("service.name") == null ? ReDebugBundle.term("Unknown service") : recording.serviceName();
                    case "Schema" -> "v" + trace.schemaVersion;
                    case "Calls" -> trace.calls.size();
                    case "Async rejected / cancelled / timed out / dropped" -> recording.metadata.getProperty("async.rejected", "0") + " / "
                        + recording.metadata.getProperty("async.cancelled", "0") + " / " + recording.metadata.getProperty("async.timed.out", "0") + " / " + recording.metadata.getProperty("async.dropped", "0");
                    default -> recording.metadata.getProperty(field[1], "");
                });
            }
            return new ReDebugBundle.Text(parts);
        }

        private void replay(boolean armFirst) {
            if (!onlineActive()) return;
            RecordingSummary selected = recordingList.getSelectedValue();
            if (selected == null) {
                showError(ReDebugBundle.message("Select a recording first."));
                return;
            }
            if (!saveSettings()) return;
            List<AgentEndpoint> targets = services.selected();
            if (armFirst && targets.size() != 1) { showError(ReDebugBundle.message("Select exactly one service for Record + resend.")); return; }
            final AgentControlClient replayClient = armFirst ? new AgentControlClient(settings.data(), targets.get(0)) : null;
            final String replayBase = settings.data().replayBaseUrl;
            final java.net.URI target;
            try { target = RequestReplayer.targetUri(selected.url(), replayBase); }
            catch (IllegalArgumentException exception) { showError(exception.getMessage()); return; }
            if (armFirst && replayBase.isBlank() && !selected.serviceName().equals("Unknown service")
                && !selected.serviceName().equals(targets.get(0).name())) {
                showError(ReDebugBundle.message("This recording belongs to another service. Set Replay base URL to the selected service before recording a replay.")); return;
            }
            String warning = (armFirst ? ReDebugBundle.message("Recording target: %s\n", targets.get(0)) : "")
                + ReDebugBundle.message("This sends %s %s again and may repeat database or external side effects.", selected.method(), target);
            if (Messages.showYesNoDialog(project, warning, ReDebugBundle.message("Replay Recorded Request"),
                Messages.getWarningIcon()) != Messages.YES) return;

            ReDebugBundle.text(status, armFirst ? "Arming recorder and replaying..." : "Replaying...");
            runAsync(() -> {
                RequestReplayer.validateRecording(selected);
                String requestId = armFirst ? java.util.UUID.randomUUID().toString() : "";
                if (armFirst) replayClient.arm(selected.method(), target.getRawPath(), "X-ReDebug-Request-ID", requestId);
                try { return RequestReplayer.replay(selected, replayBase, requestId); }
                catch (Exception failure) {
                    if (armFirst) try { replayClient.disarm(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
            }, result -> {
                ReDebugBundle.raw(replayResult, selected.method() + " " + target + "\n\n" + result);
                replayResult.setCaretPosition(0);
                inspector.setSelectedComponent(online);
                ReDebugBundle.text(status, "Replay completed");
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
            ReDebugBundle.text(status, "Error: %s", ReDebugBundle.message(message));
            Messages.showErrorDialog(project, ReDebugBundle.message(message), "ReDebug");
        }
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }
}
