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
import javax.swing.JOptionPane;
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
        private final Runnable unregisterNavigation;
        private ServiceMonitorPanel services;
        private final JButton viewNewRecordings = ReDebugBundle.button("View new recordings");
        private final JLabel status = ReDebugBundle.label("Offline history browser");
        private final JTextArea details = new JTextArea();
        private final JButton traceLinks = ReDebugBundle.button("recording.traceLinks");
        private final JTextArea replayResult = new JTextArea();
        private final JButton cancelReplay = ReDebugBundle.button("recording.cancelReplay");
        private java.util.concurrent.Future<?> activeReplay;
        private long replayVersion;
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
        private final BrowserScenarioPanel scenarios;
        private final JButton compare = ReDebugBundle.button("Compare recordings");
        private final JButton openFailure = ReDebugBundle.button("Open failure");
        private final JLabel selectionSummary = new JLabel();
        private CallNode firstFailure;
        private final java.util.Set<com.intellij.xdebugger.breakpoints.XBreakpoint<?>> replayBreakpoints = new java.util.HashSet<>();
        private record ReplayBreakpoint(com.intellij.openapi.vfs.VirtualFile file, int line, String sourceHash) {}
        private PaneGroup recordingPanes;
        private boolean showingRecording;
        private final JButton backToList = ReDebugBundle.button("Back to recordings");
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

            GettingStartedPanel help = new GettingStartedPanel(
                () -> workspace.setSelectedIndex(1),
                () -> { workspace.setSelectedComponent(online); },
                () -> { workspace.setSelectedIndex(0); refresh(); });

            JPanel languageBar = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 2));
            languageBar.add(ReDebugUi.label("Interface language", language));
            language.putClientProperty("redebug.i18n.language", true);
            language.setSelectedItem(ReDebugBundle.language());
            language.getAccessibleContext().setAccessibleName("中文 / English");
            languageBar.add(language);
            language.addActionListener(event -> { if (language.getSelectedItem() != ReDebugBundle.language()) ReDebugBundle.language((ReDebugBundle.Language) language.getSelectedItem()); });
            JPanel configuration = new JPanel(new BorderLayout());
            JTabbedPane configurationTabs = new JTabbedPane();
            ReDebugBundle.tab(configurationTabs, "Settings", settingsPanel);
            ReDebugBundle.tab(configurationTabs, "ai.debug.client", new CodexConnectionPanel(project));
            ReDebugBundle.tab(configurationTabs, "Getting started", help);
            configuration.add(languageBar, BorderLayout.NORTH);
            configuration.add(configurationTabs, BorderLayout.CENTER);
            ReDebugBundle.tab(workspace, "Settings", configuration);
            library.configureWith(() -> { workspace.setSelectedComponent(configuration); configurationTabs.setSelectedComponent(settingsPanel); });
            ReDebugBundle.tab(workspace, "Online operations", online);
            scenarios = new BrowserScenarioPanel(project, () -> settings.outputDirectoryPath().resolve(".browser-scenarios"),
                (id, requestId) -> openScenario(id, requestId, null));
            settingsPanel.onDirectoryChanged(() -> {
                navigationGeneration++;
                scenarios.directoryChanged();
                refresh();
            });
            unregisterNavigation = ScenarioNavigator.getInstance(project).registerOpenHistory(request ->
                openScenario(request.recordingId(), request.requestId(), request));
            ReDebugBundle.tab(workspace, "browser.scenarios", scenarios);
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

        private void openScenario(String id, String requestId, ScenarioNavigator.OpenBackendRequest request) {
            retryScenario(id, requestId, request, ++navigationGeneration, 0);
        }

        private long navigationGeneration;
        private void retryScenario(String id, String requestId, ScenarioNavigator.OpenBackendRequest request,
                                   long generation, int attempt) {
            if (closed || generation != navigationGeneration || request != null && request.result().isDone()) {
                if (request != null) request.fail("Navigation superseded");
                return;
            }
            try {
                library.resolveForNavigation(settings.outputDirectoryPath(), id, requestId,
                    link -> finishScenario(id, requestId, request, generation, attempt, link),
                    message -> {
                        if (request != null) request.fail(message);
                        else if (!closed && generation == navigationGeneration) showError(message);
                    });
            } catch (IllegalArgumentException invalid) {
                if (request != null) request.fail(invalid.getMessage());
                else showError(invalid.getMessage());
            }
        }

        private void finishScenario(String id, String requestId, ScenarioNavigator.OpenBackendRequest request,
                                    long generation, int attempt, RecordingLink link) {
            if (closed || generation != navigationGeneration || request != null && request.result().isDone()) {
                if (request != null) request.fail("Navigation superseded");
                return;
            }
            Path directory = link.directory();
            if (link.state() == RecordingLink.State.PENDING && attempt < 3) {
                var timer = new javax.swing.Timer(400 << attempt, e ->
                    retryScenario(id, requestId, request, generation, attempt + 1));
                timer.setRepeats(false);
                timer.start();
                return;
            }
            if (directory == null || !library.revealForNavigation(directory)) {
                String message = switch (link.state()) {
                    case CONFLICT -> "Recording ID and request ID disagree";
                    case AMBIGUOUS -> "Multiple recordings match this request";
                    default -> ReDebugBundle.message("browser.history.pending");
                };
                if (request != null) request.fail(message);
                else showError(message);
                return;
            }
            workspace.setSelectedIndex(0);
            inspector.setSelectedComponent(history);
            showRecordingDetails();
            showSelected(null, null, false, trace -> {
                var navigation = request != null ? request : new ScenarioNavigator.OpenBackendRequest(
                    id, requestId, false, new java.util.concurrent.CompletableFuture<>());
                ScenarioNavigator.getInstance(project).navigate(navigation, trace, history::jump,
                    () -> !closed && navigationGeneration == generation && history.session() != null && history.session().index.trace == trace);
            });
        }

        JPanel component() { return root; }
        HistoryDebugPanel history() { return history; }
        @Override public void close() { unregisterNavigation.run(); ReDebugBundle.unregister(root); closed = true; scenarios.close(); library.close(); settingsPanel.close(); tasks.forEach(task -> task.cancel(true)); tasks.clear(); clearReplayBreakpoints(); history.close(); graph.close(); insights.close(); if (services != null) services.close(); }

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
            JPanel requestDetails = new JPanel(new BorderLayout());
            JPanel traceActions = ReDebugUi.row();
            traceActions.add(traceLinks);
            traceLinks.setVisible(false);
            traceLinks.addActionListener(event -> traceMenu().show(traceLinks, 0, traceLinks.getHeight()));
            requestDetails.add(traceActions, BorderLayout.NORTH);
            requestDetails.add(ReDebugUi.scroll(details), BorderLayout.CENTER);
            ReDebugBundle.tab(inspector, "Request details", requestDetails);
            ReDebugBundle.tab(inspector, "Analysis", insights);
            createOnline();
            inspector.setMinimumSize(new Dimension(230, 160));
            PaneGroup split = recordingPanes = new PaneGroup(true, false, false);
            split.addPane("Recording list", library);
            split.addPane("Recording details and operations", inspector);
            split.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent event) {
                    updateRecordingLayout();
                }
            });
            JButton refresh = new JButton(com.intellij.icons.AllIcons.Actions.Refresh);
            ReDebugBundle.tooltip(refresh, "Refresh local recordings");
            ReDebugBundle.accessible(refresh, "Refresh local recordings");
            refresh.addActionListener(event -> refresh());
            JButton more = new JButton("⋯");
            ReDebugBundle.accessible(more, "More actions");
            more.addActionListener(event -> recordingMenu().show(more, 0, more.getHeight()));
            library.installActions(refresh, more, this::recordingMenu, () -> {
                if (library.selection().size() == 1) {
                    inspector.setSelectedComponent(history);
                    showRecordingDetails();
                } else if (library.selection().size() == 2) compareSelected();
            });
            compare.addActionListener(event -> compareSelected());
            openFailure.addActionListener(event -> {
                if (firstFailure != null) {
                    inspector.setSelectedComponent(history);
                    history.openFailure(firstFailure);
                }
            });
            updateRecordingActions();
            JPanel header = ReDebugUi.row();
            backToList.addActionListener(event -> { showingRecording = false; updateRecordingLayout(); library.focusList(); });
            header.add(backToList);
            header.add(selectionSummary);
            header.add(nativeDebug);
            header.add(openFailure);
            header.add(compare);
            JPanel panel = new JPanel(new BorderLayout(0, 4));
            panel.add(header, BorderLayout.NORTH);
            panel.add(split, BorderLayout.CENTER);
            updateRecordingLayout();
            return panel;
        }

        private void showRecordingDetails() {
            showingRecording = true;
            updateRecordingLayout();
            if (backToList.isVisible()) backToList.requestFocusInWindow();
        }

        private void updateRecordingLayout() {
            boolean wide = recordingPanes.getWidth() >= 900;
            recordingPanes.showPane(wide ? -1 : showingRecording ? 1 : 0);
            backToList.setVisible(!wide && showingRecording);
            updateRecordingActions();
        }

        javax.swing.JPopupMenu recordingMenu() {
            var menu = new javax.swing.JPopupMenu();
            var selected = library.selection();
            if (selected.stream().anyMatch(recording -> !recording.pinned))
                menuItem(menu, "Pin recordings", () -> pinSelected(true));
            if (selected.stream().anyMatch(recording -> recording.pinned))
                menuItem(menu, "Unpin recordings", () -> pinSelected(false));
            if (selected.size() == 1 && !selected.get(0).correlationId().isEmpty())
                menuItem(menu, "Related service recordings", () -> library.search(selected.get(0).correlationId()));
            if (selected.size() == 1) {
                menuItem(menu, "controller.debugRequest", this::debugReplay);
                if (selected.get(0) == displayedRecording && firstFailure != null)
                    menuItem(menu, "recording.debugFailure", this::debugFailure);
            }
            if (selected.size() == 1) {
                Path directory = selected.get(0).directory;
                menuItem(menu, "recording.setBaseline", () -> {
                    comparisonBaseline = directory;
                    ReDebugBundle.text(status, "recording.baselineSelected", directory.getFileName());
                });
                if (comparisonBaseline != null && !comparisonBaseline.equals(directory)) {
                    Path baseline = comparisonBaseline;
                    menuItem(menu, "recording.compareBaseline", () -> compareRecordings(List.of(baseline, directory)));
                }
            }
            menuItem(menu, "Export diagnostics", this::exportDiagnostics);
            if (!selected.isEmpty()) {
                menu.addSeparator();
                menuItem(menu, "Delete recordings", this::deleteSelected);
            }
            return menu;
        }

        private static void menuItem(javax.swing.JPopupMenu menu, String label, Runnable action) {
            var item = new javax.swing.JMenuItem(ReDebugBundle.message(label));
            item.addActionListener(event -> action.run());
            menu.add(item);
        }

        private void updateRecordingActions() {
            var selected = library.selection();
            compare.setVisible(selected.size() == 2);
            nativeDebug.setVisible(selected.size() == 1 && nativeDebug.isEnabled() && (showingRecording || recordingPanes.getWidth() >= 900));
            openFailure.setVisible(selected.size() == 1 && firstFailure != null && (showingRecording || recordingPanes.getWidth() >= 900));
            if (selected.size() == 2)
                ReDebugBundle.raw(selectionSummary, selected.get(0).directory.getFileName() + " → " + selected.get(1).directory.getFileName());
            else if (selected.size() > 2)
                ReDebugBundle.text(selectionSummary, "%s recording(s)", selected.size());
            else ReDebugBundle.raw(selectionSummary, "");
        }

        private void createOnline() {
            services = new ServiceMonitorPanel(settings::outputDirectoryPath, settings::data, this::saveSettings, value -> ReDebugBundle.content(status, value), () -> viewNewRecordings.setVisible(true));
            JPanel footer = new JPanel(new BorderLayout());
            JPanel replayActions = ReDebugUi.row();
            JButton resend = ReDebugBundle.button("Resend HTTP request"), recordResend = ReDebugBundle.button("Record + resend HTTP request");
            resend.addActionListener(event -> replay(false)); recordResend.addActionListener(event -> replay(true));
            replayActions.add(resend); replayActions.add(recordResend);
            cancelReplay.setVisible(false);
            replayActions.add(cancelReplay);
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
                showRecordingDetails();
                refresh(true);
            });
            panel.add(viewNewRecordings, BorderLayout.EAST);
            return panel;
        }

        private void openNativeHistory() {
            sourceResolver.clear();
            if (history.session() != null) NativeHistoryDebugger.open(project, history.session());
        }

        private boolean onlineActive() { return workspace.getSelectedComponent() == online; }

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
                firstFailure = null;
                nativeDebug.setEnabled(false);
                updateRecordingActions();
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

        private Path comparisonBaseline;

        private void compareSelected() {
            List<Path> selected = selectedDirectories();
            if (selected.size() != 2) { showError(ReDebugBundle.message("Select exactly two recordings to compare.")); return; }
            compareRecordings(selected);
        }

        private void compareRecordings(List<Path> selected) {
            if (analysisTask != null) analysisTask.cancel(true);
            long token = ++analysisVersion;
            showRecordingDetails();
            insights.comparison("Loading recordings...");
            inspector.setSelectedComponent(insights);
            analysisTask = runAsync(() -> RecordingAnalysis.compare(new RecordingRepository().open(selected.get(0)),
                new RecordingRepository().open(selected.get(1))), rows -> {
                    if (token == analysisVersion) {
                        String direction = selected.get(0).getFileName() + " → " + selected.get(1).getFileName();
                        insights.comparison(direction, rows.differences(), call -> openComparedFailure(selected.get(1), call));
                        insights.firstChange(rows.firstChange(), id -> openComparedSnapshot(selected.get(1), id));
                    }
                },
                error -> {
                    if (token == analysisVersion) {
                        insights.comparison("Comparison failed");
                        showError(error.getMessage());
                    }
                });
        }

        private void openComparedSnapshot(Path directory, long snapshot) {
            if (!library.revealForNavigation(directory)) {
                showError(ReDebugBundle.message("Recording is no longer in the visible list."));
                return;
            }
            inspector.setSelectedComponent(history);
            showSelected(null, snapshot);
        }

        private void openComparedFailure(Path directory, CallNode call) {
            if (!library.selectForNavigation(directory)) {
                showError(ReDebugBundle.message("Recording is no longer in the visible list."));
                return;
            }
            inspector.setSelectedComponent(history);
            showSelected(call);
        }

        private void showSelected() {
            if (library.selection().size() == 1 && library.selected() != displayedRecording)
                inspector.setSelectedComponent(history);
            showSelected(null);
        }

        private void showSelected(CallNode failure) { showSelected(failure, null); }

        private void showSelected(CallNode failure, Long snapshot) { showSelected(failure, snapshot, false); }

        private void showSelected(CallNode failure, Long snapshot, boolean openFirstFailure) {
            showSelected(failure, snapshot, openFirstFailure, trace -> {});
        }

        private void showSelected(CallNode failure, Long snapshot, boolean openFirstFailure,
                                  java.util.function.Consumer<RequestTrace> loaded) {
            if (library.selected() == null) showingRecording = false;
            updateRecordingLayout();
            RecordingSummary selected = library.selected();
            if (failure == null && selected == displayedRecording && (selected == null || history.session() != null)) {
                if (snapshot != null && selected != null) history.jump(snapshot);
                else if (openFirstFailure && firstFailure != null) history.openFailure(firstFailure);
                if (selected != null) loaded.accept(history.session().index.trace);
                return;
            }
            analysisVersion++;
            if (analysisTask != null) analysisTask.cancel(true);
            insights.setTrace(null);
            displayedRecording = selected;
            nativeDebug.setEnabled(false);
            firstFailure = null;
            updateRecordingActions();
            history.reset();
            graph.setTrace(new RequestTrace(null, 2, java.util.Collections.emptyMap(), java.util.Collections.emptyMap()));
            ReDebugBundle.raw(details, "");
            traceLinks.setVisible(selected != null && selected.metadata.containsKey("httpTrace.traceId"));
            if (selected == null) return;
            history.open(selected.directory, trace -> {
                nativeDebug.setEnabled(true);
                firstFailure = trace.calls.values().stream().filter(call -> call.failed).findFirst().orElse(null);
                updateRecordingActions();
                graph.setTrace(trace);
                insights.setTrace(trace);
                ReDebugBundle.content(details, recordingHeader(selected, trace, settings.data().includePackages));
                if (failure != null) history.openFailure(failure);
                else if (openFirstFailure && firstFailure != null) history.openFailure(firstFailure);
                if (snapshot != null) history.jump(snapshot);
                loaded.accept(trace);
            });
        }

        javax.swing.JPopupMenu traceMenu() {
            var menu = new javax.swing.JPopupMenu();
            RecordingSummary current = displayedRecording;
            if (current == null) return menu;
            String span = current.metadata.getProperty("httpTrace.spanId", "");
            String parent = current.metadata.getProperty("httpTrace.parentSpanId", "");
            boolean upstreamFound = false, downstreamFound = false;
            for (RecordingSummary related : library.traceRecordings(current)) {
                String direction = "recording.traceRelated";
                if (!parent.isEmpty() && parent.equals(related.metadata.getProperty("httpTrace.spanId"))) {
                    upstreamFound = true;
                    direction = "recording.traceUpstream";
                } else if (!span.isEmpty() && span.equals(related.metadata.getProperty("httpTrace.parentSpanId"))) {
                    downstreamFound = true;
                    direction = "recording.traceDownstream";
                }
                String status = related.metadata.getProperty("response.status", "?");
                String path = IdeaRecordingTools.requestPath(related.url());
                var item = new javax.swing.JMenuItem(ReDebugBundle.message(direction, related.serviceName(),
                    related.method(), path, status));
                item.addActionListener(event -> openTraceRecording(related));
                menu.add(item);
            }
            if (!upstreamFound && !parent.isEmpty() && !"0000000000000000".equals(parent)) {
                var missing = new javax.swing.JMenuItem(ReDebugBundle.message("recording.traceMissingParent", parent));
                missing.setEnabled(false);
                menu.add(missing);
            }
            var session = history.session();
            if (!downstreamFound && session != null && !session.index.all.isEmpty()) {
                var frames = session.index.all;
                long snapshot = frames.get(frames.size() - 1).snapshotId;
                menuItem(menu, "recording.traceLastLocalSnapshot", () -> {
                    if (displayedRecording != current || history.session() != session) return;
                    inspector.setSelectedComponent(history);
                    history.jump(snapshot);
                });
            }
            if (menu.getComponentCount() == 0) {
                var empty = new javax.swing.JMenuItem(ReDebugBundle.message("recording.traceNoRelated"));
                empty.setEnabled(false);
                menu.add(empty);
            }
            return menu;
        }

        private void openTraceRecording(RecordingSummary recording) {
            if (!library.revealForNavigation(recording.directory)) {
                showError(ReDebugBundle.message("Recording is no longer in the visible list."));
                return;
            }
            inspector.setSelectedComponent(history);
            showRecordingDetails();
            showSelected(null, null, true);
        }

        private static ReDebugBundle.Text recordingHeader(RecordingSummary recording, RequestTrace trace, String configuredPackages) {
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
                    case "Response" -> {
                        String status = recording.metadata.getProperty("response.status");
                        String dispatch = recording.metadata.getProperty("response.dispatch.status");
                        if (status != null) yield status;
                        yield dispatch == null ? ReDebugBundle.term("recording.responseUnknown")
                            : ReDebugBundle.term("recording.responseDispatchOnly", dispatch);
                    }
                    case "Async rejected / cancelled / timed out / dropped" -> recording.metadata.getProperty("async.rejected", "0") + " / "
                        + recording.metadata.getProperty("async.cancelled", "0") + " / " + recording.metadata.getProperty("async.timed.out", "0") + " / " + recording.metadata.getProperty("async.dropped", "0");
                    default -> recording.metadata.getProperty(field[1], "");
                });
            }
            if (trace.calls.isEmpty()) {
                parts.add("\n\n");
                parts.add(ReDebugBundle.term("recording.httpOnlyCapture", configuredPackages == null || configuredPackages.isBlank()
                    ? ReDebugBundle.term("recording.defaultPackageScope") : configuredPackages));
            }
            return new ReDebugBundle.Text(parts);
        }

        private void replay(boolean armFirst) {
            if (onlineActive()) replay(library.selected(), armFirst, null, null, null);
        }

        private void debugFailure() {
            var session = history.session();
            if (session == null || firstFailure == null || library.selected() != displayedRecording) return;
            CallNode observedCall = session.index.trace.calls.get(session.observedCallId());
            CallNode failure = observedCall != null && observedCall.failed ? observedCall : firstFailure;
            FrameSnapshot frame = session.index.atOrBefore(failure.callId, failure.endSequence);
            if (frame == null || frame.line < 1) {
                showError(ReDebugBundle.message("recording.noFailureLine"));
                return;
            }
            var recording = displayedRecording;
            com.intellij.openapi.application.ReadAction.nonBlocking(() -> sourceResolver.resolveCurrent(failure, frame.line))
                .inSmartMode(project)
                .expireWhen(() -> closed || displayedRecording != recording)
                .finishOnUiThread(com.intellij.openapi.application.ModalityState.NON_MODAL, resolved -> {
                    if (closed || library.selected() != recording) return;
                    if (resolved.descriptor() == null) { showError(resolved.message()); return; }
                    var file = resolved.descriptor().getFile();
                    if (!com.intellij.openapi.roots.ProjectFileIndex.getInstance(project).isInSourceContent(file)) {
                        showError(ReDebugBundle.message("recording.noFailureLine"));
                        return;
                    }
                    var document = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file);
                    if (document == null) { showError(ReDebugBundle.message("recording.noFailureLine")); return; }
                    int line = frame.line;
                    if (!resolved.exactLine() || !failure.sourceHash.equals(SourceHashCache.hash(document))) {
                        resolved.descriptor().navigate(true);
                        int declarationLine = document.getLineNumber(resolved.descriptor().getOffset()) + 1;
                        String entered = Messages.showInputDialog(project, ReDebugBundle.message("recording.confirmFailureLine"),
                            ReDebugBundle.message("recording.debugFailure"), Messages.getQuestionIcon(),
                            Integer.toString(declarationLine), null);
                        if (entered == null) return;
                        try { line = Integer.parseInt(entered.trim()); }
                        catch (NumberFormatException invalid) { showError(ReDebugBundle.message("recording.noFailureLine")); return; }
                    }
                    debugReplay(recording, new ReplayBreakpoint(file, line - 1, SourceHashCache.hash(document)));
                }).submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
        }

        private void debugReplay() { debugReplay(library.selected(), null); }

        private void debugReplay(RecordingSummary recording, ReplayBreakpoint breakpoint) {
            if (recording == null) return;
            var applications = new IdeaApplicationTools(project);
            var choices = applications.debugConfigurations(null);
            if (choices.isEmpty()) {
                showError(ReDebugBundle.message("controller.noDebugConfiguration"));
                return;
            }
            var matching = choices.stream().filter(choice -> choice.name().equals(recording.serviceName())).toList();
            Object choice;
            if (matching.size() == 1) choice = matching.get(0);
            else choice = JOptionPane.showInputDialog(workspace, ReDebugBundle.message("controller.chooseDebugConfiguration"),
                ReDebugBundle.message("controller.debugRequest"), JOptionPane.QUESTION_MESSAGE, null, choices.toArray(), choices.get(0));
            if (choice instanceof IdeaApplicationTools.DebugConfiguration configuration)
                replay(recording, true, applications, configuration.id(), breakpoint);
        }

        private com.intellij.xdebugger.breakpoints.XBreakpoint<?> installReplayBreakpoint(ReplayBreakpoint target) {
            var breakpoint = ReplayLineBreakpoint.install(project, target.file(), target.line(), target.sourceHash());
            replayBreakpoints.add(breakpoint);
            return breakpoint;
        }

        private void removeReplayBreakpoint(com.intellij.xdebugger.breakpoints.XBreakpoint<?> breakpoint) {
            if (!replayBreakpoints.remove(breakpoint) || project.isDisposed()) return;
            var manager = com.intellij.xdebugger.XDebuggerManager.getInstance(project).getBreakpointManager();
            com.intellij.openapi.application.WriteAction.run(() -> {
                if (java.util.Arrays.asList(manager.getAllBreakpoints()).contains(breakpoint)) manager.removeBreakpoint(breakpoint);
            });
        }

        private void clearReplayBreakpoints() {
            for (var breakpoint : List.copyOf(replayBreakpoints)) removeReplayBreakpoint(breakpoint);
        }

        private void replay(RecordingSummary selected, boolean armFirst, IdeaApplicationTools applications,
                            String configuration, ReplayBreakpoint breakpoint) {
            if (activeReplay != null || closed || project.isDisposed()) return;
            if (selected == null) {
                showError(ReDebugBundle.message("Select a recording first."));
                return;
            }
            if (!saveSettings()) return;
            List<AgentEndpoint> targets = services.selected();
            if (armFirst && configuration == null && targets.size() != 1) { showError(ReDebugBundle.message("Select exactly one service for Record + resend.")); return; }
            final AgentControlClient selectedClient = armFirst && configuration == null ? new AgentControlClient(settings.data(), targets.get(0)) : null;
            final String replayBase = settings.data().replayBaseUrl;
            final java.net.URI target;
            try { target = RequestReplayer.targetUri(selected.url(), replayBase); }
            catch (IllegalArgumentException exception) { showError(exception.getMessage()); return; }
            if (armFirst && configuration == null && replayBase.isBlank() && !selected.serviceName().equals("Unknown service")
                && !selected.serviceName().equals(targets.get(0).name())) {
                showError(ReDebugBundle.message("This recording belongs to another service. Set Replay base URL to the selected service before recording a replay.")); return;
            }
            String warning = (armFirst && configuration == null ? ReDebugBundle.message("Recording target: %s\n", targets.get(0)) : "")
                + ReDebugBundle.message("This sends %s %s again and may repeat database or external side effects.", selected.method(), target);
            if (Messages.showYesNoDialog(project, warning, ReDebugBundle.message("Replay Recorded Request"),
                Messages.getWarningIcon()) != Messages.YES) return;

            var captureSettings = AgentControlClient.snapshot(settings.data());
            var outputDirectory = settings.outputDirectoryPath();
            if (configuration != null) {
                try {
                    LocalApplicationReadiness.requireLocalHttp(target);
                    if (applications.debugPid(configuration) == null) applications.start(configuration, "debug");
                } catch (Exception failure) {
                    showError(failure.getMessage());
                    return;
                }
                workspace.setSelectedComponent(online);
            }
            final com.intellij.xdebugger.breakpoints.XBreakpoint<?> temporary;
            try { temporary = breakpoint == null ? null : installReplayBreakpoint(breakpoint); }
            catch (RuntimeException invalid) { showError(invalid.getMessage()); return; }
            ReDebugBundle.text(status, armFirst ? "Arming recorder and replaying..." : "Replaying...");
            long version = ++replayVersion;
            var replayStage = new java.util.concurrent.atomic.AtomicReference<ReDebugBundle.Presentation>(
                ReDebugBundle.term("controller.preparing"));
            java.util.function.Consumer<ReDebugBundle.Presentation> progress = value -> {
                replayStage.set(value);
                SwingUtilities.invokeLater(() -> {
                    if (version == replayVersion && !closed && !project.isDisposed()) ReDebugBundle.content(replayResult, value);
                });
            };
            activeReplay = runAsync(() -> {
                try {
                    RequestReplayer.validateRecording(selected);
                    AgentControlClient replayClient = selectedClient;
                    if (configuration != null) {
                        var endpoint = applications.awaitDebugAgent(configuration, outputDirectory, target,
                            key -> progress.accept(ReDebugBundle.term(key)));
                        progress.accept(ReDebugBundle.term("controller.checkingAgent"));
                        replayClient = new AgentControlClient(captureSettings, endpoint);
                        replayClient.status();
                    }
                    String requestId = armFirst ? java.util.UUID.randomUUID().toString() : "";
                    String response;
                    try {
                        if (armFirst) {
                            progress.accept(ReDebugBundle.term("controller.arming"));
                            replayClient.arm(selected.method(), target.getRawPath(), "X-ReDebug-Request-ID", requestId);
                        }
                        progress.accept(configuration != null
                            ? ReDebugBundle.term("controller.waitingDebugResponse", requestId)
                            : ReDebugBundle.term("controller.sending"));
                        if (configuration != null) {
                            try (var observation = DebugRequestObservation.start(replayClient, requestId,
                                    () -> progress.accept(ReDebugBundle.term("controller.requestObserved", requestId)))) {
                                response = RequestReplayer.replay(selected, replayBase, requestId,
                                    RequestReplayer.DEBUG_REQUEST_TIMEOUT);
                            }
                        } else response = RequestReplayer.replay(selected, replayBase, requestId);
                    } catch (Exception failure) {
                        if (armFirst) try { replayClient.disarmAfterRequest(requestId); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                        throw failure;
                    }
                    if (!armFirst) return response;
                    String result = response + "\n\nX-ReDebug-Request-ID: " + requestId;
                    try {
                        replayClient.disarmAfterRequest(requestId);
                    } catch (java.io.IOException cleanup) {
                        return result + "\n\n" + ReDebugBundle.message("recording.cleanupFailed", cleanup.getMessage());
                    }
                    return result;
                } finally {
                    if (temporary != null) SwingUtilities.invokeLater(() -> removeReplayBreakpoint(temporary));
                }
            }, result -> {
                finishReplay();
                ReDebugBundle.raw(replayResult, selected.method() + " " + target + "\n\n" + result);
                replayResult.setCaretPosition(0);
                workspace.setSelectedComponent(online);
                ReDebugBundle.text(status, "Replay completed");
                if (armFirst) refresh();
            }, error -> {
                finishReplay();
                ReDebugBundle.content(replayResult, ReDebugBundle.parts(
                    replayStage.get(), "\n\n", ReDebugBundle.term("Error: %s",
                        error.getMessage() == null ? error.toString() : error.getMessage())));
            });
            cancelReplay.setVisible(true);
            cancelReplay.addActionListener(event -> {
                if (activeReplay == null || !activeReplay.cancel(true)) return;
                if (temporary != null) removeReplayBreakpoint(temporary);
                finishReplay();
                ReDebugBundle.text(replayResult, "recording.replayCancelled");
            });
        }

        private void finishReplay() {
            replayVersion++;
            activeReplay = null;
            cancelReplay.setVisible(false);
            for (var listener : cancelReplay.getActionListeners()) cancelReplay.removeActionListener(listener);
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
