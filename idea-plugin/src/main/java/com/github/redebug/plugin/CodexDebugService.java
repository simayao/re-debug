package com.github.redebug.plugin;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class CodexDebugService implements Disposable {
    private final Project project;
    private CodexMcpServer server;
    private Path claudeConfig;
    public CodexDebugService(Project project) { this.project = project; }
    synchronized String start() throws java.io.IOException {
        if (server == null) server = new CodexMcpServer(new IdeaDebugTools(project));
        return server.configuration();
    }
    synchronized String claudeCommand() throws IOException {
        if (server == null) throw new IllegalStateException("MCP server is stopped");
        if (claudeConfig == null || !Files.exists(claudeConfig)) {
            // The JDK creates temporary files with owner-only permissions on POSIX.
            Path config = Files.createTempFile("redebug-claude-", ".json");
            try {
                Files.writeString(config, server.claudeConfiguration());
                config.toFile().deleteOnExit();
                claudeConfig = config;
            } catch (IOException failure) {
                Files.deleteIfExists(config);
                throw failure;
            }
        }
        String path = claudeConfig.toString();
        // Use PowerShell quoting on Windows and POSIX shell quoting elsewhere.
        return "claude --mcp-config '" + path.replace("'", SystemInfo.isWindows ? "''" : "'\"'\"'") + "'";
    }
    synchronized void stop() {
        try {
            if (server != null) server.close();
        } finally {
            server = null;
            if (claudeConfig != null) {
                try { Files.deleteIfExists(claudeConfig); }
                catch (IOException ignored) { /* deleteOnExit is the fallback. */ }
                claudeConfig = null;
            }
        }
    }
    @Override public void dispose() { stop(); }
}
