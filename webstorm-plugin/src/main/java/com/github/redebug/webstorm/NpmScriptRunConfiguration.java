package com.github.redebug.webstorm;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunConfigurationBase;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMExternalizerUtil;
import com.intellij.openapi.util.WriteExternalException;
import org.jdom.Element;

/**
 * A standalone "npm run <script>" run configuration. Deliberately independent of
 * the JS-aware npm configuration types so the plugin works without depending on
 * their internal APIs; the process still shows up in the standard Run tool window.
 */
public final class NpmScriptRunConfiguration extends RunConfigurationBase<NpmScriptRunConfiguration>
        implements com.intellij.execution.configurations.LocatableConfiguration {
    private String script = "";

    NpmScriptRunConfiguration(Project project, ConfigurationFactory factory, String name) {
        super(project, factory, name);
    }

    public String script() { return script; }

    public void setScript(String script) { this.script = script == null ? "" : script.trim(); }

    @Override public RunProfileState getState(Executor executor, ExecutionEnvironment environment)
            throws ExecutionException {
        String name = script.trim();
        if (name.isEmpty()) throw new ExecutionException("No npm script configured");
        GeneralCommandLine command = new GeneralCommandLine(NpmScriptRunner.executable())
            .withWorkDirectory(getProject().getBasePath())
            .withParameters("run", name)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE);
        return NpmScriptRunner.state(this, environment, command);
    }

    @Override public void checkConfiguration() throws RuntimeConfigurationException {
        if (script.trim().isEmpty()) throw new RuntimeConfigurationException("No npm script configured");
    }

    @Override public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
        return new NpmScriptSettingsEditor();
    }

    @Override public void readExternal(Element element) throws InvalidDataException {
        super.readExternal(element);
        script = JDOMExternalizerUtil.readField(element, "script", "");
    }

    @Override public void writeExternal(Element element) throws WriteExternalException {
        super.writeExternal(element);
        JDOMExternalizerUtil.writeField(element, "script", script);
    }

    @Override public String suggestedName() {
        String name = script.trim();
        return name.isEmpty() ? null : "npm run " + name;
    }

    @Override public boolean isGeneratedName() {
        return getName().equals(suggestedName());
    }
}
