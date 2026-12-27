package com.github.redebug.webstorm;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.CommandLineState;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.KillableProcessHandler;
import com.intellij.execution.process.ProcessAdapter;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.runners.ExecutionEnvironment;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Starts the npm process and tracks live instances so MCP tools can stop them. */
final class NpmScriptRunner {
    private static final Map<String, KillableProcessHandler> RUNNING = new ConcurrentHashMap<>();
    private static final Map<String, Integer> EXIT_CODES = new ConcurrentHashMap<>();

    private NpmScriptRunner() {}

    static String executable() {
        return com.intellij.openapi.util.SystemInfo.isWindows ? "npm.cmd" : "npm";
    }

    static CommandLineState state(NpmScriptRunConfiguration configuration, ExecutionEnvironment environment,
                                  GeneralCommandLine command) {
        return new CommandLineState(environment) {
            @Override protected com.intellij.execution.process.ProcessHandler startProcess()
                    throws ExecutionException {
                KillableProcessHandler handler = new KillableProcessHandler(command);
                String script = configuration.script().trim();
                RUNNING.put(script, handler);
                EXIT_CODES.remove(script);
                handler.addProcessListener(new ProcessAdapter() {
                    @Override public void processTerminated(ProcessEvent event) {
                        RUNNING.remove(script, handler);
                        EXIT_CODES.put(script, event.getExitCode());
                    }
                });
                return handler;
            }
        };
    }

    static boolean running(String script) {
        KillableProcessHandler handler = RUNNING.get(script);
        return handler != null && !handler.isProcessTerminated() && !handler.isProcessTerminating();
    }

    static Integer exitCode(String script) {
        return EXIT_CODES.get(script);
    }

    static void stop(String script) {
        KillableProcessHandler handler = RUNNING.get(script);
        if (handler == null) throw new IllegalArgumentException("No running process for script: " + script);
        handler.killProcess();
    }

    static java.util.List<String> runningScripts() {
        return RUNNING.entrySet().stream().filter(entry -> running(entry.getKey()))
            .map(Map.Entry::getKey).sorted().toList();
    }

    static void forget(String script) {
        RUNNING.remove(script);
        EXIT_CODES.remove(script);
    }
}
