package com.github.redebug.webstorm;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Project-level holder for the WebStorm MCP server (npm script control for AI agents). */
@Service(Service.Level.PROJECT)
public final class WsMcpService implements Disposable {
    private final Project project;
    private WsMcpServer server;
    private Path claudeConfig;

    public WsMcpService(Project project) {
        this.project = project;
        Disposer.register(this, this::stop);
    }

    public static WsMcpService getInstance(Project project) {
        return project.getService(WsMcpService.class);
    }

    public synchronized String start() throws IOException {
        if (server == null) server = new WsMcpServer(new WsRunTools(project));
        return server.configuration();
    }

    /** Command for Claude Code: {@code claude --mcp-config <temporary JSON file>}. */
    public synchronized String claudeCommand() throws IOException {
        if (server == null) throw new IllegalStateException("MCP server is stopped");
        if (claudeConfig == null || !Files.exists(claudeConfig)) {
            // The JDK creates temporary files with owner-only permissions on POSIX.
            Path config = Files.createTempFile("redebug-webstorm-claude-", ".json");
            try {
                Files.writeString(config, server.claudeConfiguration());
                config.toFile().deleteOnExit();
                claudeConfig = config;
            } catch (IOException failure) {
                Files.deleteIfExists(config);
                throw failure;
            }
        }
        return "claude --mcp-config '" + claudeConfig + "'";
    }

    public synchronized String codexConfiguration() throws IOException {
        if (server == null) throw new IllegalStateException("MCP server is stopped");
        return server.configuration();
    }

    public synchronized void stop() {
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

    public synchronized boolean running() { return server != null; }

    @Override public void dispose() { stop(); }
}
