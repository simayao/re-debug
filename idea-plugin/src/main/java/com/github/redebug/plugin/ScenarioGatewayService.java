package com.github.redebug.plugin;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Project-level holder for the WebStorm scenario gateway. The tool window
 * toggles it; when enabled the gateway survives project reopen through
 * {@link com.intellij.ide.util.PropertiesComponent}.
 */
public final class ScenarioGatewayService implements Disposable {
    private static final String ENABLED = "redebug.browser.webstormGateway";
    private final Project project;
    private ScenarioGateway gateway;
    final ScenarioSession session = new ScenarioSession();

    public ScenarioGatewayService(Project project) {
        this.project = project;
        Disposer.register(this, () -> closeGateway());
        if (PropertiesComponent.getInstance(project).getBoolean(ENABLED, false)) {
            try {
                start();
            } catch (IOException unavailable) {
                // A busy loopback port must not block project open; the user can restart it from the panel.
            }
        }
    }

    public static ScenarioGatewayService getInstance(Project project) {
        return project.getService(ScenarioGatewayService.class);
    }

    /** @return the connection string {@code port:token} for the WebStorm plugin. */
    public synchronized String start() throws IOException {
        if (gateway == null) {
            Path directory = RecorderSettings.getInstance(project).outputDirectoryPath().resolve(".browser-scenarios");
            gateway = new ScenarioGateway(directory, session, (path, body) ->
                ScenarioNavigator.getInstance(project).openBackend(body));
        }
        PropertiesComponent.getInstance(project).setValue(ENABLED, true);
        return gateway.connection();
    }

    public synchronized void stop() {
        PropertiesComponent.getInstance(project).setValue(ENABLED, false);
        closeGateway();
    }

    public synchronized boolean running() {
        return gateway != null;
    }

    /** Returns the live connection string, or null when the gateway is stopped. */
    public synchronized String connection() {
        return gateway == null ? null : gateway.connection();
    }

    private void closeGateway() {
        if (gateway != null) {
            try {
                gateway.close();
            } catch (RuntimeException ignored) {
                // The server may already be stopped during project teardown.
            }
            gateway = null;
        }
    }

    @Override public void dispose() {
        closeGateway();
    }
}
