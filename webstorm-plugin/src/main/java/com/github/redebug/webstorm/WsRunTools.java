package com.github.redebug.webstorm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.impl.ExecutionManagerImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.project.Project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** MCP backend: npm scripts of the WebStorm project as runnable, stoppable processes. */
final class WsRunTools implements WsMcpServer.Backend {
    private final Project project;

    WsRunTools(Project project) { this.project = project; }

    @Override public JsonArray tools() {
        JsonArray tools = new JsonArray();
        add(tools, "ws_scripts_list", "List the npm scripts defined in this WebStorm project's package.json, with their commands.", "");
        add(tools, "ws_script_run", "Run an npm script as a WebStorm run configuration, so the process appears in the Run tool window. Stops an already running instance of the same script first. The request is asynchronous; poll ws_run_status for progress.", "script:string");
        add(tools, "ws_script_stop", "Stop the running process of an npm script.", "script:string");
        add(tools, "ws_run_status", "List ReDebug npm scripts with their running state and last exit code.", "");
        add(tools, "ws_script_ensure", "Start only if idle. Never stop an existing script.", "script:string");
        add(tools, "ws_script_release", "Stop only the specified script execution.", "script:string,execution:string");
        return tools;
    }

    private static void add(JsonArray tools, String name, String description, String parameters) {
        JsonObject tool = new JsonObject();
        tool.addProperty("name", name);
        tool.addProperty("description", description);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        for (String part : parameters.split(",")) {
            if (part.isBlank()) continue;
            String[] bits = part.split(":");
            JsonObject parameter = new JsonObject();
            parameter.addProperty("type", bits.length > 1 ? bits[1].trim() : "string");
            properties.add(bits[0].trim(), parameter);
            required.add(bits[0].trim());
        }
        schema.add("properties", properties);
        schema.add("required", required);
        tool.add("inputSchema", schema);
        tools.add(tool);
    }

    @Override public JsonElement call(String name, JsonObject args) throws Exception {
        if (name.equals("ws_scripts_list")) return scripts();
        if (name.equals("ws_run_status")) return status();
        if (name.equals("ws_script_run")) return run(text(args, "script"), true);
        if (name.equals("ws_script_ensure")) return run(text(args, "script"), false);
        if (name.equals("ws_script_release")) {
            String execution = text(args, "execution");
            if (!execution.matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid execution");
            return stop(text(args, "script"), execution);
        }
        if (name.equals("ws_script_stop")) return stop(text(args, "script"), null);
        throw new IllegalArgumentException("Unknown tool: " + name);
    }

    private JsonObject scripts() throws IOException {
        Path root = projectPath();
        Path manifest = root.resolve("package.json");
        if (!Files.isRegularFile(manifest)) throw new IOException("No package.json in the project root: " + root);
        JsonObject parsed = JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
        JsonObject result = new JsonObject();
        result.addProperty("root", root.toString());
        JsonArray items = new JsonArray();
        if (parsed.has("scripts") && parsed.get("scripts").isJsonObject()) {
            for (var entry : parsed.getAsJsonObject("scripts").entrySet()) {
                if (!entry.getValue().isJsonPrimitive()) continue;
                JsonObject item = new JsonObject();
                item.addProperty("script", entry.getKey());
                item.addProperty("command", entry.getValue().getAsString());
                items.add(item);
            }
        }
        result.add("scripts", items);
        return result;
    }

    private JsonObject run(String script, boolean restart) throws Exception {
        requireScript(script);
        if (restart) edt(() -> {
            // Stop an existing instance first so a restart behaves predictably.
            for (var descriptor : runningDescriptors(script)) {
                if (!descriptor.getProcessHandler().isProcessTerminating())
                    ExecutionManagerImpl.stopProcess(descriptor);
            }
            return null;
        });
        return edt(() -> {
            try {
                if (project.isDisposed()) throw new IllegalStateException("Project is closed");
                RunManager manager = RunManager.getInstance(project);
                RunnerAndConfigurationSettings settings =
                    manager.findConfigurationByTypeAndName(NpmScriptRunConfigurationType.ID, configurationName(script));
                if (settings == null) {
                    NpmScriptRunConfiguration configuration = new NpmScriptRunConfiguration(
                        project, NpmScriptRunConfigurationType.getInstance().factory(), configurationName(script));
                    configuration.setScript(script);
                    settings = manager.createConfiguration(configuration, NpmScriptRunConfigurationType.getInstance().factory());
                    settings.setTemporary(false);
                    manager.addConfiguration(settings);
                }
                var environment = ExecutionEnvironmentBuilder.create(DefaultRunExecutor.getRunExecutorInstance(), settings).build();
                var managerImpl = (ExecutionManagerImpl) ExecutionManager.getInstance(project);
                if (!restart && (!runningDescriptors(script).isEmpty() || managerImpl.isStarting(environment)))
                    throw new IllegalStateException("Script already running or starting");
                environment.assignNewExecutionId();
                managerImpl.restartRunProfile(environment);
                JsonObject result = new JsonObject();
                result.addProperty("execution", Long.toString(environment.getExecutionId()));
                result.addProperty("script", script);
                result.addProperty("state", "start_requested");
                return result;
            } catch (ExecutionException failure) {
                throw new IllegalStateException("WebStorm could not start the script: " + failure.getMessage(), failure);
            }
        });
    }

    private JsonObject stop(String script, String execution) throws Exception {
        requireScript(script);
        return edt(() -> {
            var descriptors = runningDescriptors(script).stream().filter(d -> execution == null
                || execution.equals(Long.toString(d.getExecutionId()))).toList();
            if (descriptors.isEmpty()) throw new IllegalArgumentException("No running process for script: " + script);
            for (var descriptor : descriptors) {
                if (!descriptor.getProcessHandler().isProcessTerminating())
                    ExecutionManagerImpl.stopProcess(descriptor);
            }
            JsonObject result = new JsonObject();
            result.addProperty("script", script);
            result.addProperty("state", "stop_requested");
            return result;
        });
    }

    private JsonObject status() throws Exception {
        return edt(() -> {
            JsonObject result = new JsonObject();
            JsonArray items = new JsonArray();
            RunManager manager = RunManager.getInstance(project);
            for (NpmScriptRunConfiguration configuration
                    : manager.getConfigurationsList(NpmScriptRunConfigurationType.getInstance())
                        .stream().filter(candidate -> candidate instanceof NpmScriptRunConfiguration)
                        .map(candidate -> (NpmScriptRunConfiguration) candidate).toList()) {
                String script = configuration.script().trim();
                if (script.isEmpty()) continue;
                JsonObject item = new JsonObject();
                item.addProperty("script", script);
                var running = runningDescriptors(script);
                item.addProperty("running", !running.isEmpty());
                if (running.size() == 1) item.addProperty("execution", Long.toString(running.get(0).getExecutionId()));
                Integer exit = NpmScriptRunner.exitCode(script);
                if (exit != null) item.addProperty("exitCode", exit);
                items.add(item);
            }
            result.add("scripts", items);
            return result;
        });
    }

    private java.util.List<com.intellij.execution.ui.RunContentDescriptor> runningDescriptors(String script) {
        ExecutionManagerImpl manager = (ExecutionManagerImpl) ExecutionManager.getInstance(project);
        return manager.getRunningDescriptors(candidate ->
            candidate.getConfiguration() instanceof NpmScriptRunConfiguration configuration
                && script.equals(configuration.script().trim()));
    }

    private void requireScript(String script) throws IOException {
        if (script.isBlank()) throw new IllegalArgumentException("script is required");
        if (!hasScript(script)) throw new IllegalArgumentException("Unknown npm script: " + script
            + "; call ws_scripts_list first");
    }

    private boolean hasScript(String script) throws IOException {
        for (var item : scripts().getAsJsonArray("scripts")) {
            if (script.equals(item.getAsJsonObject().get("script").getAsString())) return true;
        }
        return false;
    }

    private static String text(JsonObject args, String key) {
        if (!args.has(key) || !args.get(key).isJsonPrimitive()) throw new IllegalArgumentException("Missing " + key);
        return args.get(key).getAsString();
    }

    private Path projectPath() {
        if (project.getBasePath() == null) throw new IllegalStateException("The project has no base path");
        return Path.of(project.getBasePath());
    }

    private String configurationName(String script) { return "ReDebug npm run " + script; }

    private <T> T edt(Computable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(() -> action.get());
        if (ApplicationManager.getApplication().isDispatchThread()) task.run();
        else ApplicationManager.getApplication().invokeLater(task);
        try { return task.get(10, TimeUnit.SECONDS); }
        catch (TimeoutException timeout) { task.cancel(false); throw timeout; }
        catch (InterruptedException interrupted) { task.cancel(false); Thread.currentThread().interrupt(); throw interrupted; }
    }
}
