package com.github.redebug.plugin;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.RunConfigurationExtension;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.RunConfigurationBase;
import com.intellij.execution.configurations.RunnerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class ReDebugRunConfigurationExtension extends RunConfigurationExtension {
    @Override
    public boolean isApplicableFor(@NotNull RunConfigurationBase<?> configuration) {
        return true;
    }

    @Override
    public <T extends RunConfigurationBase<?>> void updateJavaParameters(@NotNull T configuration,
                                                                          @NotNull JavaParameters params,
                                                                          @Nullable RunnerSettings runnerSettings) {
        AgentInjectionSupport.inject(configuration, params);
    }

    @Override
    public <T extends RunConfigurationBase<?>> void updateJavaParameters(@NotNull T configuration,
                                                                         @NotNull JavaParameters params,
                                                                         @Nullable RunnerSettings runnerSettings,
                                                                         @NotNull Executor executor) throws ExecutionException {
        if (ReDebugExecutor.EXECUTOR_ID.equals(executor.getId())) {
            if (!AgentInjectionSupport.inject(configuration, params, true)) {
                throw new ExecutionException(ReDebugMessages.message("redebug.executor.injectionFailed"));
            }
        } else {
            updateJavaParameters(configuration, params, runnerSettings);
        }
    }

    @Override
    public boolean isEnabledFor(@NotNull RunConfigurationBase configuration, @Nullable RunnerSettings runnerSettings) {
        return true;
    }
}
