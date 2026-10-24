package com.github.redebug.plugin;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.ui.Messages;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider;
import com.intellij.xdebugger.frame.XSuspendContext;
import java.util.function.Consumer;

/** Offline XDebugger backend. All commands are local history queries. */
final class HistoryDebugProcess extends XDebugProcess {
    private final HistorySessionController controller;
    private final SourceResolver source;
    private final Object identity = new Object();
    private volatile boolean stopped;
    private javax.swing.SwingWorker<HistorySession, Void> filterTask;
    private HistoryNavigationPanel navigationPanel;

    HistoryDebugProcess(XDebugSession session, HistorySession history) {
        super(session);
        controller = new HistorySessionController(history);
        source = new SourceResolver(session.getProject());
        controller.onChange(this::publish);
    }
    HistorySessionController controller() { return controller; }
    @Override public XDebuggerEditorsProvider getEditorsProvider() {
        return new XDebuggerEditorsProvider() {
            @Override public FileType getFileType() { return PlainTextFileType.INSTANCE; }
            @Override public boolean isEvaluateExpressionFieldEnabled() { return false; }
            @Override public com.intellij.openapi.editor.Document createDocument(com.intellij.openapi.project.Project project,
                    String text, XSourcePosition position, com.intellij.xdebugger.evaluation.EvaluationMode mode) {
                // Some platform versions initialize a watch editor even without an evaluator.
                return com.intellij.openapi.editor.EditorFactory.getInstance().createDocument(text);
            }
        };
    }
    @Override public void sessionInitialized() {
        getSession().setPauseActionSupported(false);
        getSession().addSessionListener(new XDebugSessionListener() {
            @Override public void stackFrameChanged() {
                // Query the backend session, never cast a frontend debugger tree node.
                if (getSession().getCurrentStackFrame() instanceof HistorySuspendContext.Frame frame)
                    controller.observe(frame.layer.identity().callId);
                if (navigationPanel != null) navigationPanel.refresh(controller.view());
            }
            @Override public void sessionStopped() { stop(); }
        });
        publish(controller.view());
    }
    private void publish(HistoryView view) {
        if (view == null) return;
        // getSourcePosition is also queried by toolbar/data-context updates on EDT. Resolve PSI once
        // in a cancellable background read action, and give the UI cached positions only.
        com.intellij.openapi.application.ReadAction.nonBlocking(() -> new HistorySuspendContext(view, controller, source, identity))
            .coalesceBy(this)
            .expireWhen(() -> stopped || getSession().getProject().isDisposed() || !controller.isCurrent(view.version()))
            .finishOnUiThread(ModalityState.NON_MODAL, context -> {
                if (!stopped && controller.isCurrent(view.version())) {
                    getSession().positionReached(context);
                    context.selectObserved(getSession(), view.observedCallId());
                    if (navigationPanel != null) navigationPanel.refresh(view);
                }
            }).submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
    }
    void navigate(Consumer<HistorySession> command) {
        cancelFiltering();
        if (!stopped) controller.update(command);
    }
    void transform(Consumer<HistorySession> operation) {
        cancelFiltering();
        HistorySession copy = controller.copy();
        if (stopped || copy == null) return;
        long revision = controller.revision();
        javax.swing.SwingWorker<HistorySession, Void> task = new javax.swing.SwingWorker<>() {
            @Override protected HistorySession doInBackground() { operation.accept(copy); return copy; }
            @Override protected void done() {
                if (isCancelled() || stopped) return;
                try { controller.replace(revision, get()); }
                catch (Exception failure) { getSession().reportError("Cannot filter recording: " + failure.getMessage()); }
                finally { if (filterTask == this) filterTask = null; }
            }
        };
        filterTask = task; task.execute();
    }
    void cancelFiltering() { if (filterTask != null) { filterTask.cancel(true); filterTask = null; } }
    @Override public com.intellij.xdebugger.ui.XDebugTabLayouter createTabLayouter() {
        return new com.intellij.xdebugger.ui.XDebugTabLayouter() {
            @Override public void registerAdditionalContent(com.intellij.execution.ui.RunnerLayoutUi ui) {
                navigationPanel = new HistoryNavigationPanel(HistoryDebugProcess.this);
                ui.addContent(ui.createContent("ReDebugHistoryNavigation", navigationPanel, ReDebugBundle.message("History navigation"), null, navigationPanel),
                    0, com.intellij.execution.ui.layout.PlaceInGrid.bottom, false);
            }
        };
    }
    boolean jump(long id) {
        HistorySession snapshot = controller.copy();
        if (snapshot == null || snapshot.index.get(id) == null) return false;
        navigate(history -> history.jump(id)); return true;
    }
    @Override public void registerAdditionalActions(DefaultActionGroup left, DefaultActionGroup top, DefaultActionGroup settings) {
        top.addSeparator();
        add(top, "First historical snapshot", com.intellij.icons.AllIcons.Actions.Play_first, HistorySession::first);
        add(top, "Previous historical snapshot", com.intellij.icons.AllIcons.Actions.Back, history -> history.move(-1));
        add(top, "Next historical snapshot", com.intellij.icons.AllIcons.Actions.Forward, history -> history.move(1));
        add(top, "Last historical snapshot", com.intellij.icons.AllIcons.Actions.Play_last, HistorySession::last);
        add(top, "Back in history", com.intellij.icons.AllIcons.Actions.Undo, HistorySession::back);
        top.add(new AnAction(ReDebugBundle.message("Jump to snapshot…"), ReDebugBundle.message("Jump directly to recorded data"), com.intellij.icons.AllIcons.Actions.Search) {
            @Override public void actionPerformed(AnActionEvent event) {
                String input = Messages.showInputDialog(getSession().getProject(), ReDebugBundle.message("Recorded snapshot ID"), ReDebugBundle.message("ReDebug History"), null);
                if (input == null) return;
                try { if (!jump(Long.parseLong(input.trim()))) getSession().reportError(ReDebugBundle.message("Snapshot was not captured; position unchanged")); }
                catch (NumberFormatException invalid) { getSession().reportError(ReDebugBundle.message("Enter a numeric snapshot ID")); }
            }
        });
        for (HistorySession.Scope scope : HistorySession.Scope.values()) settings.add(new AnAction(ReDebugBundle.message("History scope: %s", ReDebugBundle.message(scope.name()))) {
            @Override public void actionPerformed(AnActionEvent event) { transform(history -> history.setScope(scope)); }
        });
        top.add(new AnAction(ReDebugBundle.message("Filter historical snapshots…"), ReDebugBundle.message("Filter recorded positions"), com.intellij.icons.AllIcons.General.Filter) {
            @Override public void actionPerformed(AnActionEvent event) {
                String filter = Messages.showInputDialog(getSession().getProject(), ReDebugBundle.message("Class / method contains (empty clears filter)"), ReDebugBundle.message("History Filter"), null);
                if (filter == null) return;
                String line = Messages.showInputDialog(getSession().getProject(), ReDebugBundle.message("Source line (empty means all lines)"), ReDebugBundle.message("History Filter"), null);
                if (line == null) return;
                try {
                    int number = line.isBlank() ? -1 : Integer.parseInt(line.trim());
                    if (number != -1 && number < 1) throw new NumberFormatException();
                    transform(history -> history.filter(filter, number));
                } catch (NumberFormatException invalid) { getSession().reportError(ReDebugBundle.message("Enter a positive source line or leave it empty")); }
            }
        });
    }
    private void add(DefaultActionGroup group, String label, javax.swing.Icon icon, Consumer<HistorySession> operation) {
        group.add(new AnAction(ReDebugBundle.message(label), ReDebugBundle.message("Read-only navigation through recorded data"), icon) {
            @Override public void actionPerformed(AnActionEvent event) { navigate(operation); }
            @Override public void update(AnActionEvent event) { event.getPresentation().setText(ReDebugBundle.message(label)); event.getPresentation().setEnabled(!stopped); }
            @Override public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        });
    }
    @Override public boolean checkCanPerformCommands() { return false; }
    @Override public boolean checkCanInitBreakpoints() { return false; }
    private void reject() { if (!stopped) getSession().reportMessage("Read-only history: use historical snapshot navigation", com.intellij.openapi.ui.MessageType.INFO); }
    @Override public void startPausing() { reject(); }
    @Override public void startStepInto(XSuspendContext context) { reject(); }
    @Override public void startStepInto() { reject(); }
    @Override public void startStepOver(XSuspendContext context) { reject(); }
    @Override public void startStepOver() { reject(); }
    @Override public void startStepOut(XSuspendContext context) { reject(); }
    @Override public void startStepOut() { reject(); }
    @Override public void startForceStepInto(XSuspendContext context) { reject(); }
    @Override public void resume(XSuspendContext context) { reject(); }
    @Override public void resume() { reject(); }
    @Override public void runToPosition(XSourcePosition position, XSuspendContext context) { reject(); }
    @Override public void runToPosition(XSourcePosition position) { reject(); }
    @Override public void stop() {
        stopped = true; cancelFiltering(); controller.close(); source.clear();
        if (navigationPanel != null) navigationPanel.refresh(null);
    }
    @Override public String getCurrentStateMessage() { return "ReDebug History · read-only recorded data"; }
}
