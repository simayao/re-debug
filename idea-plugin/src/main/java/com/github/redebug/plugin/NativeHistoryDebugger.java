package com.github.redebug.plugin;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.xdebugger.*;

final class NativeHistoryDebugger {
    private NativeHistoryDebugger() {}
    static void open(Project project, HistorySession history) {
        if (history == null || history.cursor() == null) {
            Messages.showInfoMessage(project, ReDebugBundle.message("Select a recording with captured line snapshots first."), ReDebugBundle.message("ReDebug History"));
            return;
        }
        HistorySession initial = history.copy();
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) return;
            XDebuggerManager manager = XDebuggerManager.getInstance(project);
            for (HistoryDebugProcess process : manager.getDebugProcesses(HistoryDebugProcess.class)) {
                HistorySession existing = process.controller().copy();
                if (existing != null && java.util.Objects.equals(existing.index.trace.directory, initial.index.trace.directory)) {
                    process.jump(initial.cursor().snapshotId);
                    // Select the existing history tab even when another debugger owns the visible tab.
                    // Use the public process-handler entry point, without accessing async debugger UI internals.
                    com.intellij.execution.ui.RunContentManager.getInstance(project).toFrontRunContent(
                        com.intellij.execution.executors.DefaultDebugExecutor.getDebugExecutorInstance(), process.getProcessHandler());
                    return;
                }
            }
            try {
                String name = initial.index.trace.directory == null ? "recording" : initial.index.trace.directory.getFileName().toString();
                manager.startSessionAndShowTab(ReDebugBundle.message("ReDebug History · Read-only · %s", name),
                    null, new XDebugProcessStarter() {
                        @Override public XDebugProcess start(XDebugSession session) {
                            return new HistoryDebugProcess(session, initial);
                        }
                    });
            } catch (com.intellij.execution.ExecutionException failure) {
                Messages.showErrorDialog(project, failure.getMessage(), ReDebugBundle.message("Cannot open ReDebug History"));
            }
        }, ModalityState.NON_MODAL);
    }
}
