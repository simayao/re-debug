package com.github.redebug.plugin;

import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.DefaultJavaProgramRunner;
import org.jetbrains.annotations.NotNull;

public final class ReDebugProgramRunner extends DefaultJavaProgramRunner {
    @Override
    public @NotNull String getRunnerId() {
        return ReDebugExecutor.EXECUTOR_ID;
    }

    @Override
    public boolean canRun(@NotNull String executorId, @NotNull RunProfile profile) {
        return ReDebugExecutor.EXECUTOR_ID.equals(executorId)
            && profile instanceof ApplicationConfiguration
            && super.canRun(DefaultRunExecutor.EXECUTOR_ID, profile);
    }
}
