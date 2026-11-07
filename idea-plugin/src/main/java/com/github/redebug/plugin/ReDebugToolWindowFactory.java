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
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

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
        private final RecorderSettingsPanel settingsPanel;
        private final RecordingLibraryPanel library;
        private ServiceMonitorPanel services;
        private final JButton viewNewRecordings = ReDebugBundle.button("View new recordings");
        private final JLabel status = ReDebugBundle.label("Offline history browser");
        private final JTextArea details = new JTextArea();
        private final JTextArea replayResult = new JTextArea();
        private final CallGraphCanvas graph = new CallGraphCanvas();
        private final HistoryDebugPanel history;
        private final TraceInsightsPanel insights;
        private long analysisVersion;
        private java.util.concurrent.Future<?> analysisTask;
        private final JPanel online = new JPanel(new BorderLayout());
        private final java.util.Set<java.util.concurrent.FutureTask<?>> tasks = new java.util.HashSet<>();
        private RecordingSummary displayedRecording;
        private boolean closed;
        private final JTabbedPane inspector = new JTabbedPane();
        private final SourceResolver sourceResolver;
        private final JTabbedPane workspace = new JTabbedPane();
        private final JButton nativeDebug = ReDebugBundle.button("Open in IDEA Debugger");

        ReDebugPanel(Project project) {
            this.project = project;
            this.sourceResolver = new SourceResolver(project);
            this.settings = RecorderSettings.getInstance(project);
            this.settingsPanel = new RecorderSettingsPanel(project, settings,
                value -> ReDebugBundle.content(status, value), this::showError);
            this.history = new HistoryDebugPanel(sourceResolver, graph::select);
            this.insights = new TraceInsightsPanel(call -> { history.selectCall(call); inspector.setSelectedIndex(0); });
            this.library = new RecordingLibraryPanel(this::showSelected,
                value -> ReDebugBundle.content(status, value), this::showError,
                () -> viewNewRecordings.setVisible(false));
            root.putClientProperty(OpenNativeHistoryAction.CALLBACK, (Runnable) this::openNativeHistory);
            root.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            ReDebugBundle.tab(workspace, "Recordings", createRecordings());
            ReDebugBundle.tab(workspace, "Settings", settingsPanel);
            ReDebugBundle.tab(workspace, "Getting started", new GettingStartedPanel(
                () -> workspace.setSelectedIndex(1),
                () -> { workspace.setSelectedIndex(0); inspector.setSelectedComponent(online); },
                () -> { workspace.setSelectedIndex(0); refresh(); }));
            workspace.addTab("Codex", new CodexConnectionPanel(project));
            JPanel languageBar = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 2));
            languageBar.add(ReDebugUi.label("Interface language", language));
            language.putClientProperty("redebug.i18n.language", true);
            language.setSelectedItem(ReDebugBundle.language());
            language.getAccessibleContext().setAccessibleName("中文 / English");
            languageBar.add(language); root.add(languageBar, BorderLayout.NORTH);
            language.addActionListener(event -> { if (language.getSelectedItem() != ReDebugBundle.language()) ReDebugBundle.language((ReDebugBundle.Language) language.getSelectedItem()); });
            root.add(workspace, BorderLayout.CENTER);
            root.add(createStatusBar(), BorderLayout.SOUTH);
            nativeDebug.setEnabled(false);
            nativeDebug.addActionListener(event -> openNativeHistory());
            status.addPropertyChangeListener("text", event -> status.setToolTipText(status.getText()));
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
        @Override public void close() { ReDebugBundle.unregister(root); closed = true; library.close(); settingsPanel.close(); tasks.forEach(task -> task.cancel(true)); tasks.clear(); history.close(); graph.close(); insights.close(); if (services != null) services.close(); }

        private JPanel createRecordings() {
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
            PaneGroup split = new PaneGroup(true, false);
            split.addPane("Recording list", library);
            split.addPane("Recording details and operations", inspector);
            split.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent event) {
                    split.setHorizontal(split.getWidth() >= 900);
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
                RecordingSummary selected = library.selected();
                if (selected != null && !selected.correlationId().isEmpty()) library.search(selected.correlationId());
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
            services = new ServiceMonitorPanel(settings::outputDirectoryPath, settings::data, this::saveSettings, value -> ReDebugBundle.content(status, value), () -> viewNewRecordings.setVisible(true));
            JPanel footer = new JPanel(new BorderLayout());
            JPanel replayActions = ReDebugUi.row();
            JButton resend = ReDebugBundle.button("Resend HTTP request"), recordResend = ReDebugBundle.button("Record + resend HTTP request");
            resend.addActionListener(event -> replay(false)); recordResend.addActionListener(event -> replay(true));
            replayActions.add(resend); replayActions.add(recordResend);
            replayActions.add(ReDebugUi.hint("Replay sends a real request. Record + resend requires one selected service."));
            footer.add(replayActions, BorderLayout.NORTH);
            ReDebugBundle.text(replayResult, "Select a recording to resend its HTTP request.");
            JScrollPane result = ReDebugUi.scroll(replayResult); result.setPreferredSize(new Dimension(400, 75));
            footer.add(result, BorderLayout.CENTER);
            PaneGroup panes = new PaneGroup(false, false);
            panes.addPane("Services", services); panes.addPane("Replay result", footer);
            online.add(panes, BorderLayout.CENTER);
            services.addHierarchyListener(event -> {
                if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0) updateMonitorActivity();
            });
        }

        private void updateMonitorActivity() {
            if (services != null) services.setActive(!closed && services.isShowing() && onlineActive());
        }

        private JPanel createStatusBar() {
            JPanel panel = new JPanel(new BorderLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 4, 8));
            status.setMinimumSize(new Dimension(0, status.getPreferredSize().height));
            panel.add(status, BorderLayout.CENTER);
            viewNewRecordings.setVisible(false);
            viewNewRecordings.addActionListener(event -> {
                workspace.setSelectedIndex(0);
                inspector.setSelectedIndex(0);
                refresh(true);
            });
            panel.add(viewNewRecordings, BorderLayout.EAST);
            return panel;
        }

        private void openNativeHistory() {
            sourceResolver.clear();
            if (history.session() != null) NativeHistoryDebugger.open(project, history.session());
        }

        private boolean onlineActive() { return workspace.getSelectedIndex() == 0 && inspector.getSelectedComponent() == online; }

        private boolean saveSettings() { return settingsPanel.save(); }

        void refresh() { refresh(false); }

        private void refresh(boolean selectNew) {
            if (closed) return;
            try { library.refresh(settingsPanel.outputDirectory(), selectNew); }
            catch (IllegalArgumentException invalid) { showError(invalid.getMessage()); }
        }
        private List<Path> selectedDirectories() { return library.selectedDirectories(); }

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
            if (analysisTask != null) analysisTask.cancel(true);
            long token = ++analysisVersion;
            insights.comparison(ReDebugBundle.message("Loading recordings..."));
            inspector.setSelectedComponent(insights);
            analysisTask = runAsync(() -> RecordingAnalysis.compare(new RecordingRepository().open(selected.get(0)),
                new RecordingRepository().open(selected.get(1))), text -> { if (token == analysisVersion) insights.comparison(text); },
                error -> { if (token == analysisVersion) showError(error.getMessage()); });
        }

        private void showSelected() {
            RecordingSummary selected = library.selected();
            if (selected == displayedRecording && (selected == null || history.session() != null)) return;
            analysisVersion++;
            if (analysisTask != null) analysisTask.cancel(true);
            insights.setTrace(null);
            displayedRecording = selected;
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
            RecordingSummary selected = library.selected();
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

        private <T> java.util.concurrent.Future<?> runAsync(CheckedSupplier<T> operation, java.util.function.Consumer<T> success) {
            return runAsync(operation, success, exception -> showError(exception.getMessage() == null
                ? exception.toString() : exception.getMessage()));
        }

        private <T> java.util.concurrent.Future<?> runAsync(CheckedSupplier<T> operation,
                                  java.util.function.Consumer<T> success,
                                  java.util.function.Consumer<Exception> failure) {
            java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(operation::get) {
                @Override protected void done() {
                    SwingUtilities.invokeLater(() -> {
                        tasks.remove(this);
                        if (isCancelled() || closed || project.isDisposed()) return;
                        try { success.accept(get()); }
                        catch (java.util.concurrent.ExecutionException error) {
                            Throwable cause = error.getCause();
                            if (!(cause instanceof InterruptedException)
                                && !(cause instanceof java.util.concurrent.CancellationException))
                                failure.accept(cause instanceof Exception ? (Exception) cause : error);
                        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    });
                }
            };
            if (closed || project.isDisposed()) { task.cancel(false); return task; }
            tasks.add(task);
            ApplicationManager.getApplication().executeOnPooledThread(task);
            return task;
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
