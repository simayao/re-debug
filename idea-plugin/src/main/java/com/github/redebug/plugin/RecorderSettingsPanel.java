package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Consumer;

/** Owns the settings draft, validation and persistence; no recording or network operations. */
final class RecorderSettingsPanel extends JPanel implements AutoCloseable {
    private final Project project;
    private final RecorderSettings settings;
    private final Consumer<ReDebugBundle.Presentation> status;
    private final Consumer<String> errors;
    private final JPanel root = this;
    private final JLabel settingsFeedback = new JLabel();
    private final SettingsDraftMonitor settingsMonitor;
    private final JCheckBox enabled = ReDebugBundle.checkBox("Inject recorder into Java run/debug configurations");
    private final JCheckBox projectOnly = ReDebugBundle.checkBox("Only capture current project code");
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
    private final JTextField redactedFields = new JTextField();
    private final JCheckBox redactJdbc = ReDebugBundle.checkBox("Redact JDBC parameter values");
    private final JComboBox<String> startupMode = new JComboBox<>(new String[]{"eager", "lazy"});
    private final JComboBox<String> stackMode = new JComboBox<String>(new String[]{"trace", "full"});

    RecorderSettingsPanel(Project project, RecorderSettings settings,
                          Consumer<ReDebugBundle.Presentation> status, Consumer<String> errors) {
        super(new BorderLayout());
        this.project = project; this.settings = settings; this.status = status; this.errors = errors;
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
        add(createSettings(), BorderLayout.CENTER);
        loadSettings();
        settingsMonitor = new SettingsDraftMonitor(this, this::updateSettingsFeedback);
        updateSettingsFeedback();
    }

    Path outputDirectory() {
        if (output.getText().trim().isEmpty()) throw new IllegalArgumentException(ReDebugBundle.message("Recordings directory is required."));
        return Paths.get(com.intellij.openapi.components.PathMacroManager.getInstance(project)
            .expandPath(output.getText().trim())).toAbsolutePath();
    }
    private void showError(String message) { errors.accept(message); }
    @Override public void close() { settingsMonitor.close(); ReDebugBundle.unregister(launchScopes); }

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
        addSetting(capture, "Project code only", projectOnly, "Capture classes from project module output directories only; unknown locations and JAR files are excluded. Restart the target application to apply.");
        addSetting(capture, "Concurrent recordings", concurrency, "recording.capacity.hint");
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
        save.addActionListener(event -> save());
        footer.add(ReDebugUi.hint("Restart the application to apply recorder changes."), BorderLayout.CENTER);
        footer.add(save, BorderLayout.EAST);
        ReDebugBundle.accessible(settingsFeedback, "Settings validation");
        settingsFeedback.addPropertyChangeListener("text", event -> settingsFeedback.setToolTipText(settingsFeedback.getText()));
        footer.add(settingsFeedback, BorderLayout.SOUTH);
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

    private void loadSettings() {
        RecorderSettings.Data data = settings.data();
        recordingLimits.load(data);
        enabled.setSelected(data.enabled);
        projectOnly.setSelected(data.projectOnly);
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

    private java.util.Map<String, JTextField> validatedFields() {
        return java.util.Map.of("port", port, "concurrency", concurrency, "asyncWait", asyncWait,
            "output", output, "historicalRoot", historicalSourceRoot, "baseUrl", baseUrl,
            "method", requestMethod, "path", requestPath, "header", requestHeader, "headerValue", requestHeaderValue);
    }

    private void updateSettingsFeedback() {
        validatedFields().values().forEach(field -> field.putClientProperty("JComponent.outline", null));
        try {
            RecorderSettingsValidation.validate(settingsDraft(), false);
            launchScopes.validateDraft();
            recordingLimits.values();
            ReDebugBundle.text(settingsFeedback, settingsMonitor != null && settingsMonitor.isModified()
                ? "Unsaved settings changes" : "No unsaved settings changes");
        } catch (IllegalArgumentException invalid) {
            if (invalid instanceof RecorderSettingsValidation.Invalid fieldError) {
                JTextField field = validatedFields().get(fieldError.field);
                if (field != null) field.putClientProperty("JComponent.outline", "error");
            }
            ReDebugBundle.text(settingsFeedback, "Settings need attention: %s", invalid.getMessage());
        }
    }

    private RecorderSettingsValidation.Draft settingsDraft() {
        return new RecorderSettingsValidation.Draft(port.getText(), concurrency.getText(), asyncWait.getText(),
            output.getText(), historicalSourceRoot.getText(), baseUrl.getText(), requestMethod.getText(),
            requestPath.getText(), requestHeader.getText(), requestHeaderValue.getText());
    }

    private Runnable onDirectoryChanged = () -> {};
    void onDirectoryChanged(Runnable callback) { onDirectoryChanged = callback; }

    boolean save() {
        RecorderSettings.Data data = settings.data();
        final RecorderSettingsValidation.Values validated;
        try { validated = RecorderSettingsValidation.validate(settingsDraft(), true); }
        catch (IllegalArgumentException invalid) { showError(invalid.getMessage()); return false; }
        int controlPort = validated.port();
        int maxConcurrentRecordings = validated.concurrency();
        long asyncWaitMillis = validated.asyncWait();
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
        data.projectOnly = projectOnly.isSelected();
        Path previous = settings.outputDirectoryPath();
        data.outputDirectory = output.getText().trim();
        data.includePackages = packages.getText().trim();
        data.replayBaseUrl = baseUrl.getText().trim();
        data.stackMode = String.valueOf(stackMode.getSelectedItem());
        data.startupMode = String.valueOf(startupMode.getSelectedItem());
        data.requestMethod = requestMethod.getText().trim(); data.requestPath = requestPath.getText().trim();
        data.requestHeader = requestHeader.getText().trim(); data.requestHeaderValue = requestHeaderValue.getText().trim();
        data.historicalSourceRoot = historicalSourceRoot.getText().trim();
        if (!previous.equals(settings.outputDirectoryPath())) onDirectoryChanged.run();
        if (settingsMonitor != null) settingsMonitor.markSaved();
        status.accept(ReDebugBundle.term("Settings saved. Restart the target application to apply Agent changes."));
        return true;
    }

}
