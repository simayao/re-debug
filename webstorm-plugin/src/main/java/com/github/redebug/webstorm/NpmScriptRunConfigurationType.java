package com.github.redebug.webstorm;

import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/** Run configuration type for "npm run <script>" started by ReDebug. */
public final class NpmScriptRunConfigurationType implements ConfigurationType {
    public static final String ID = "ReDebugNpmScript";

    private final Factory factory = new Factory(this);

    /** Returns the registered instance, or null when the extension is not loaded. */
    public static NpmScriptRunConfigurationType getInstance() {
        return ConfigurationType.CONFIGURATION_TYPE_EP.findExtensionOrFail(NpmScriptRunConfigurationType.class);
    }

    @Override public String getDisplayName() {
        return "ReDebug npm script";
    }

    @Override public @NlsContexts.ConfigurableName String getConfigurationTypeDescription() {
        return "Runs an npm script from the project's package.json; used by the ReDebug MCP tools.";
    }

    @Override public Icon getIcon() {
        return com.intellij.icons.AllIcons.Actions.Execute;
    }

    @Override public @NotNull ConfigurationFactory[] getConfigurationFactories() {
        return new ConfigurationFactory[]{factory};
    }

    @Override public String getId() {
        return ID;
    }

    public Factory factory() {
        return factory;
    }

    public static final class Factory extends ConfigurationFactory {
        private Factory(ConfigurationType type) { super(type); }

        @Override public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
            return new NpmScriptRunConfiguration(project, this, "npm run");
        }

        @Override public @NotNull String getId() {
            return ID + ".factory";
        }
    }
}
