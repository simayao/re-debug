package com.github.redebug.plugin;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.xdebugger.breakpoints.XBreakpoint;

final class ReplayLineBreakpoint {
    private ReplayLineBreakpoint() {}

    static XBreakpoint<?> install(Project project, VirtualFile file, int line, String sourceHash) {
        var document = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file);
        var type = com.intellij.xdebugger.XDebuggerUtil.getInstance()
            .findBreakpointType(com.intellij.debugger.ui.breakpoints.JavaLineBreakpointType.class);
        if (document == null || !sourceHash.equals(SourceHashCache.hash(document))
                || line < 0 || line >= document.getLineCount()
                || !type.canPutAt(file, line, project)) {
            throw new IllegalArgumentException(ReDebugBundle.message("recording.noFailureLine"));
        }
        var manager = com.intellij.xdebugger.XDebuggerManager.getInstance(project).getBreakpointManager();
        return com.intellij.openapi.application.WriteAction.compute(() -> {
            if (manager.findBreakpointAtLine(type, file, line) != null) {
                throw new IllegalStateException(ReDebugBundle.message("recording.breakpointExists"));
            }
            var breakpoint = manager.addLineBreakpoint(type, file.getUrl(), line,
                type.createBreakpointProperties(file, line));
            breakpoint.setSuspendPolicy(com.intellij.xdebugger.breakpoints.SuspendPolicy.THREAD);
            breakpoint.setTemporary(true);
            return breakpoint;
        });
    }

}
