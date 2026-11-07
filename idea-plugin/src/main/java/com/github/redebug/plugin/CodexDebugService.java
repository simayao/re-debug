package com.github.redebug.plugin;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;

public final class CodexDebugService implements Disposable {
    private final Project project;
    private CodexMcpServer server;
    public CodexDebugService(Project project) { this.project = project; }
    synchronized String start() throws java.io.IOException {
        if (server == null) server = new CodexMcpServer(new IdeaDebugTools(project));
        return server.configuration();
    }
    synchronized void stop() { if (server != null) { server.close(); server = null; } }
    @Override public void dispose() { stop(); }
}
