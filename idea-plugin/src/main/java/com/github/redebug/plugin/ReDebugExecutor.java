package com.github.redebug.plugin;

import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.openapi.util.IconLoader;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;

public final class ReDebugExecutor extends DefaultRunExecutor {
    public static final String EXECUTOR_ID = "ReDebug.Run";
    private static final Icon ICON = IconLoader.getIcon("/icons/redebugToolWindow.svg", ReDebugExecutor.class);

    @Override
    public @NotNull String getId() {
        return EXECUTOR_ID;
    }

    @Override
    public String getContextActionId() {
        return "ReDebug.RunContext";
    }

    @Override
    public @NotNull Icon getIcon() {
        return ICON;
    }

    @Override
    public @NotNull Icon getRerunIcon() {
        return ICON;
    }

    @Override
    public @NotNull String getActionName() {
        return ReDebugMessages.message("redebug.executor.name");
    }

    @Override
    public String getDescription() {
        return ReDebugMessages.message("redebug.executor.description");
    }

    @Override
    public @NotNull String getStartActionText() {
        return getActionName();
    }

    @Override
    public @NotNull String getStartActionText(@NotNull String configurationName) {
        return configurationName.isEmpty() ? getStartActionText()
            : ReDebugMessages.message("redebug.executor.start", shortenNameIfNeeded(configurationName));
    }
}
