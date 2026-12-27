package com.github.redebug.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.execution.DefaultExecutionTarget;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.Executor;
import com.intellij.execution.ExecutorRegistry;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.ExecutionManagerImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;

import javax.swing.SwingUtilities;
import java.time.Duration;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Project-local application lifecycle, called on the IDE event thread. */
final class IdeaApplicationTools {
    private static final Key<String> PROCESS_ID = Key.create("redebug.application.processId");
    private static final String SPRING_BOOT = "SpringBootApplicationConfigurationType";
    private final Project project;

    IdeaApplicationTools(Project project) { this.project = project; }

    JsonObject list() {
        JsonArray configurations = new JsonArray();
        var executors = applicationExecutors();
        for (var settings : RunManager.getInstance(project).getAllSettings()) {
            if (!supported(settings)) continue;
            JsonObject item = describe(settings);
            JsonArray modes = new JsonArray();
            executors.forEach((mode, executor) -> {
                if (runner(settings, executor) != null) modes.add(mode);
            });
            item.add("modes", modes);
            configurations.add(item);
        }
        JsonArray processes = new JsonArray();
        var manager = manager();
        for (var descriptor : processes()) {
            JsonObject item = new JsonObject();
            item.addProperty("process", processId(descriptor));
            item.addProperty("execution", Long.toString(descriptor.getExecutionId()));
            item.addProperty("name", descriptor.getDisplayName());
            if (descriptor.getProcessHandler() instanceof OSProcessHandler handler) {
                item.addProperty("pid", handler.getProcess().pid());
            }
            item.addProperty("state", descriptor.getProcessHandler().isProcessTerminating() ? "stopping" : "running");
            JsonArray settings = new JsonArray();
            for (var configuration : manager.getConfigurations(descriptor)) {
                if (supported(configuration)) settings.add(describe(configuration));
            }
            item.add("configurations", settings);
            JsonArray modes = new JsonArray();
            for (Executor executor : manager.getExecutors(descriptor)) modes.add(executor.getId());
            item.add("executors", modes);
            processes.add(item);
        }
        JsonObject result = new JsonObject();
        result.add("configurations", configurations);
        result.add("processes", processes);
        return result;
    }

    record DebugConfiguration(String id, String name) {
        @Override public String toString() { return name; }
    }

    List<DebugConfiguration> debugConfigurations(com.intellij.openapi.module.Module module) {
        var candidates = RunManager.getInstance(project).getAllSettings().stream()
            .filter(IdeaApplicationTools::supported)
            .filter(settings -> runner(settings, DefaultDebugExecutor.getDebugExecutorInstance()) != null)
            .toList();
        if (module != null) {
            var local = candidates.stream().filter(settings -> settings.getConfiguration()
                instanceof com.intellij.execution.configurations.ModuleBasedConfiguration<?, ?> configuration
                    && module.equals(configuration.getConfigurationModule().getModule())).toList();
            if (!local.isEmpty()) candidates = local;
        }
        return candidates.stream().map(settings -> new DebugConfiguration(settings.getUniqueID(), settings.getName())).toList();
    }

    Long debugPid(String configuration) {
        var manager = manager();
        List<RunContentDescriptor> matching = processes().stream()
            .filter(descriptor -> manager.getConfigurations(descriptor).stream()
                .anyMatch(settings -> configuration.equals(settings.getUniqueID())))
            .toList();
        if (matching.isEmpty()) return null;
        if (matching.size() != 1) throw new IllegalStateException("Multiple processes use this configuration");
        var descriptor = matching.get(0);
        if (descriptor.getProcessHandler().isProcessTerminating()
                || manager.getExecutors(descriptor).stream().noneMatch(executor ->
                    executor.getId().equals(DefaultDebugExecutor.getDebugExecutorInstance().getId()))) {
            throw new IllegalStateException("Stop the active Run or stopping process before debugging");
        }
        if (descriptor.getProcessHandler() instanceof OSProcessHandler handler) return handler.getProcess().pid();
        throw new IllegalStateException("The debug process has no local PID");
    }

    AgentEndpoint awaitDebugAgent(String configuration, java.nio.file.Path recordings, java.net.URI target,
                                 java.util.function.Consumer<String> progress) throws Exception {
        progress.accept("controller.waitingProcess");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Long pid;
        do {
            FutureTask<Long> lookup = new FutureTask<>(() -> debugPid(configuration));
            SwingUtilities.invokeLater(lookup);
            pid = lookup.get(5, TimeUnit.SECONDS);
            if (pid != null) break;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        if (pid == null) throw new TimeoutException("IDEA did not start the debug process. Check the Run/Debug console.");
        progress.accept("controller.waitingListener");
        return LocalApplicationReadiness.await(pid, recordings, target, Duration.ofSeconds(30));
    }

    JsonObject process(String id) {
        for (var entry : list().getAsJsonArray("processes")) {
            JsonObject process = entry.getAsJsonObject();
            if (id.equals(process.get("process").getAsString())) return process;
        }
        throw new IllegalArgumentException("Unknown or exited process; list applications again");
    }

    JsonObject start(String id, String mode) throws ExecutionException {
        var executors = applicationExecutors();
        Executor executor = executors.get(mode);
        if (executor == null) throw new IllegalArgumentException("mode must be run, debug or redebug");
        var settings = RunManager.getInstance(project).getAllSettings().stream()
            .filter(candidate -> supported(candidate) && id.equals(candidate.getUniqueID()))
            .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown configuration; list applications again"));
        var runner = runner(settings, executor);
        if (runner == null) throw new IllegalArgumentException("Configuration does not support this mode");
        var manager = manager();
        if (processes().stream().anyMatch(descriptor -> manager.getConfigurations(descriptor).contains(settings))) {
            throw new IllegalStateException("Configuration already has an active process; stop it before starting again");
        }
        for (Executor candidate : executors.values()) {
            var activeRunner = runner(settings, candidate);
            if (activeRunner != null && manager.isStarting(ExecutionEnvironmentBuilder.create(candidate, settings)
                    .target(DefaultExecutionTarget.INSTANCE).build())) {
                throw new IllegalStateException("IDEA is starting an application; list applications before retrying");
            }
        }
        var environment = ExecutionEnvironmentBuilder.create(executor, settings).target(DefaultExecutionTarget.INSTANCE).build();
        environment.assignNewExecutionId();
        manager.restartRunProfile(environment);
        JsonObject result = describe(settings);
        result.addProperty("execution", Long.toString(environment.getExecutionId()));
        result.addProperty("state", "start_requested");
        result.addProperty("mode", mode);
        return result;
    }

    JsonObject stop(String id) {
        var descriptor = processes().stream().filter(candidate -> id.equals(processId(candidate)))
            .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown or exited process; list applications again"));
        if (!descriptor.getProcessHandler().isProcessTerminating()) ExecutionManagerImpl.stopProcess(descriptor);
        JsonObject result = new JsonObject();
        result.addProperty("process", id);
        result.addProperty("state", "stop_requested");
        return result;
    }

    private ExecutionManagerImpl manager() { return (ExecutionManagerImpl) ExecutionManager.getInstance(project); }

    private List<RunContentDescriptor> processes() {
        return manager().getDescriptors(IdeaApplicationTools::supported).stream()
            .filter(descriptor -> descriptor.getProcessHandler() != null && !descriptor.getProcessHandler().isProcessTerminated())
            .distinct().toList();
    }

    private static boolean supported(RunnerAndConfigurationSettings settings) {
        return settings != null && (settings.getConfiguration() instanceof ApplicationConfiguration
            || SPRING_BOOT.equals(settings.getType().getId()));
    }

    private static ProgramRunner<?> runner(RunnerAndConfigurationSettings settings, Executor executor) {
        return ProgramRunner.getRunner(executor.getId(), settings.getConfiguration());
    }

    private static Map<String, Executor> applicationExecutors() {
        Map<String, Executor> executors = new LinkedHashMap<>();
        executors.put("run", DefaultRunExecutor.getRunExecutorInstance());
        executors.put("debug", DefaultDebugExecutor.getDebugExecutorInstance());
        Executor redebug = ExecutorRegistry.getInstance().getExecutorById(ReDebugExecutor.EXECUTOR_ID);
        if (redebug != null) executors.put("redebug", redebug);
        return executors;
    }

    private static JsonObject describe(RunnerAndConfigurationSettings settings) {
        JsonObject item = new JsonObject();
        item.addProperty("configuration", settings.getUniqueID());
        item.addProperty("name", settings.getName());
        item.addProperty("type", settings.getType().getId());
        return item;
    }

    private static String processId(RunContentDescriptor descriptor) {
        var handler = descriptor.getProcessHandler();
        String id = handler.getUserData(PROCESS_ID);
        if (id == null) {
            id = UUID.randomUUID().toString();
            handler.putUserData(PROCESS_ID, id);
        }
        return id;
    }
}
