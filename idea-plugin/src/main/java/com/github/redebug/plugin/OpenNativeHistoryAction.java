package com.github.redebug.plugin;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;

/** Also exposes history opening through IDEA's Tools menu and Find Action. */
public final class OpenNativeHistoryAction extends DumbAwareAction {
    static final String CALLBACK = "redebug.openNativeHistory";
    @Override public void update(AnActionEvent event) {
        event.getPresentation().setText(ReDebugBundle.message("Open ReDebug History in IDEA Debugger"));
        event.getPresentation().setDescription(ReDebugBundle.message("Open the selected recorded snapshot in the native read-only debugger"));
    }
    @Override public void actionPerformed(AnActionEvent event) {
        if (event.getProject() == null) return;
        ToolWindow window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("ReDebug");
        if (window == null) return;
        window.show(() -> {
            for (com.intellij.ui.content.Content content : window.getContentManager().getContents()) {
                Object callback = content.getComponent().getClientProperty(CALLBACK);
                if (callback instanceof Runnable action) { action.run(); return; }
            }
        });
    }
}
