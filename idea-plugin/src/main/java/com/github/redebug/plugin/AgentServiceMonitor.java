package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/** Bounded parallel checks; each client is bound to one immutable process identity. */
final class AgentServiceMonitor implements AutoCloseable {
    record Service(AgentEndpoint endpoint, String state, String lastRecording, String detail) {}
    record Result(AgentEndpoint endpoint, boolean success, String message) {}
    private final ExecutorService workers = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "redebug-services"); thread.setDaemon(true); return thread;
    });

    List<Service> scan(Path directory, RecorderSettings.Data settings) throws Exception {
        List<AgentEndpoint> endpoints = AgentEndpoint.discover(directory);
        // Capture credentials and filters before submitting concurrent checks.
        List<AgentControlClient> clients = endpoints.stream().map(endpoint -> new AgentControlClient(settings, endpoint)).toList();
        List<Callable<Service>> checks = new ArrayList<>();
        for (int i = 0; i < endpoints.size(); i++) {
            AgentEndpoint endpoint = endpoints.get(i); AgentControlClient client = clients.get(i);
            checks.add(() -> {
                try {
                    JsonObject status = JsonParser.parseString(client.status()).getAsJsonObject();
                    return new Service(endpoint, field(status, "state", "unknown"), field(status, "lastRecording", ""), detail(status));
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
                catch (Exception failure) { return new Service(endpoint, "unavailable", "", message(failure)); }
            });
        }
        List<Future<Service>> pending = workers.invokeAll(checks, 8, TimeUnit.SECONDS);
        List<Service> services = new ArrayList<>();
        for (int i = 0; i < pending.size(); i++) {
            Future<Service> future = pending.get(i);
            if (future.isCancelled()) services.add(new Service(endpoints.get(i), "unavailable", "", "Status check timed out"));
            else services.add(future.get());
        }
        if (!settings.automaticControlPort && endpoints.stream().noneMatch(endpoint -> endpoint.port() == settings.controlPort)) {
            try {
                JsonObject status = JsonParser.parseString(new AgentControlClient(settings).status()).getAsJsonObject();
                String instance = field(status, "instanceId", "");
                if (instance.isBlank()) throw new IllegalArgumentException("Agent identity is missing; restart with the updated Agent");
                AgentEndpoint manual = new AgentEndpoint(Long.parseLong(field(status, "processId", "0")), settings.controlPort, instance,
                    field(status, "serviceName", "Manual Agent"), field(status, "module", ""), field(status, "mainClass", ""));
                services.add(new Service(manual, field(status, "state", "unknown"), field(status, "lastRecording", ""), detail(status)));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
            catch (Exception failure) {
                services.add(new Service(new AgentEndpoint(0, settings.controlPort, "", "Manual Agent", "", ""), "unavailable", "", message(failure)));
            }
        }
        return List.copyOf(services);
    }

    /** Construct on the UI thread, execute off it. Selection/settings changes cannot retarget a command. */
    static Callable<List<Result>> command(List<AgentEndpoint> targets, RecorderSettings.Data settings, boolean arm) {
        return command(targets, settings, arm ? "arm" : "disarm");
    }
    static Callable<List<Result>> command(List<AgentEndpoint> targets, RecorderSettings.Data settings, String action) {
        return command(targets, settings, action, ignored -> {});
    }

    static Callable<List<Result>> command(List<AgentEndpoint> targets, RecorderSettings.Data settings,
                                          String action, java.util.function.Consumer<Result> progress) {
        List<AgentEndpoint> endpoints = List.copyOf(targets);
        List<AgentControlClient> clients = endpoints.stream().map(endpoint -> new AgentControlClient(settings, endpoint)).toList();
        return () -> {
            if (endpoints.isEmpty()) return List.of();
            ExecutorService commands = Executors.newFixedThreadPool(Math.min(4, endpoints.size()), task -> {
                Thread thread = new Thread(task, "redebug-command"); thread.setDaemon(true); return thread;
            });
            record Completed(int index, Result result) {}
            CompletionService<Completed> completed = new ExecutorCompletionService<>(commands);
            List<Future<Completed>> pending = new ArrayList<>();
            try {
                for (int i = 0; i < endpoints.size(); i++) {
                    final int index = i;
                    pending.add(completed.submit(() -> new Completed(index,
                        execute(endpoints.get(index), clients.get(index), action))));
                }
                Result[] results = new Result[endpoints.size()];
                for (int i = 0; i < endpoints.size(); i++) {
                    Completed item = completed.take().get();
                    results[item.index()] = item.result();
                    progress.accept(item.result());
                }
                return List.of(results);
            } finally {
                pending.forEach(task -> task.cancel(true));
                commands.shutdownNow();
            }
        };
    }

    private static Result execute(AgentEndpoint endpoint, AgentControlClient client, String action) throws InterruptedException {
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (endpoint.instance().isBlank()) throw new IllegalArgumentException("Refresh services to verify this Agent's identity before controlling it");
            String response = switch (action) {
                case "start" -> client.startContinuous(); case "stop" -> client.stopContinuous();
                case "arm" -> client.arm(); case "prepare" -> client.prepare(); case "disarm" -> client.disarm();
                default -> throw new IllegalArgumentException("Unknown recorder action");
            };
            JsonObject status = JsonParser.parseString(response).getAsJsonObject();
            return new Result(endpoint, true, field(status, "state", "unknown"));
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw interrupted; }
        catch (Exception failure) { return new Result(endpoint, false, message(failure)); }
    }

    private static String detail(JsonObject status) {
        String error = field(status, "lastError", "");
        if (status.has("inFlight")) return ReDebugBundle.message("Active: %s · Completed: %s · Failed: %s · Interrupted: %s",
            field(status, "inFlight", "0"), field(status, "completedRecordings", "0"),
            field(status, "failedRecordings", "0"), field(status, "interruptedAdmissions", "0"))
            + (status.has("bufferedBytes") ? " · " + ReDebugBundle.message("Buffer: %s MiB · Queue: %s · Waiting: %s · Skipped: %s · Timed out: %s",
                Long.toString(status.get("bufferedBytes").getAsLong() / (1024 * 1024)), field(status, "writerQueueDepth", "0"),
                field(status, "waitingAdmissions", "0"), field(status, "skippedAdmissions", "0"), field(status, "timedOutAdmissions", "0")) : "")
            + (error.isEmpty() ? "" : " · " + error);
        if (!error.isEmpty() || !status.has("preparation")) return error;
        JsonObject preparation = status.getAsJsonObject("preparation");
        return "Instrumentation " + field(preparation, "phase", "unknown") + " · "
            + field(preparation, "classesPrepared", "0") + " classes · "
            + (preparation.has("elapsedNanos") ? preparation.get("elapsedNanos").getAsLong() / 1000000 : 0) + "ms";
    }
    private static String field(JsonObject object, String key, String fallback) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : fallback;
    }
    private static String message(Exception failure) { return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage(); }
    @Override public void close() { workers.shutdownNow(); }
}
