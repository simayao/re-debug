package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The HTTP worker waits for an actual editor result. Never block the event thread. */
public final class ScenarioNavigator {
    private final Project project;
    private volatile Consumer<OpenBackendRequest> openHistory;

    public ScenarioNavigator(Project project) { this.project = project; }

    public static ScenarioNavigator getInstance(Project project) {
        return project.getService(ScenarioNavigator.class);
    }

    Runnable registerOpenHistory(Consumer<OpenBackendRequest> callback) {
        openHistory = callback;
        return () -> { if (openHistory == callback) openHistory = null; };
    }

    record OpenBackendRequest(String recordingId, String requestId, boolean originalEntry, CompletableFuture<JsonObject> result,
                              long callId,long sequence) {
        OpenBackendRequest(String id,String requestId,boolean root,CompletableFuture<JsonObject> result) {
            this(id,requestId,root,result,0,0);
        }
        void fail(String message) { result.complete(failure(message)); }
    }

    void localWrite(String id,String requestId,long call,long sequence,Consumer<String> error) {
        var request = new OpenBackendRequest(id,requestId,false,new CompletableFuture<>(),call,sequence);
        var callback = openHistory;
        if (callback == null) { error.accept("Open ReDebug in IDEA first"); return; }
        request.result().completeOnTimeout(failure("Navigation timed out"),15,TimeUnit.SECONDS)
            .thenAccept(result -> {
                if (result.has("error")) javax.swing.SwingUtilities.invokeLater(() -> error.accept(string(result,"error")));
            });
        callback.accept(request);
    }

    ScenarioGateway.Result openBackend(JsonObject body) {
        var request = new OpenBackendRequest(string(body, "recordingId"), string(body, "requestId"),
            "root".equals(string(body, "target")), new CompletableFuture<>(),
            body.has("callId") ? body.get("callId").getAsLong() : 0,
            body.has("sequence") ? body.get("sequence").getAsLong() : 0);
        if (request.recordingId().isEmpty() && request.requestId().isEmpty())
            return new ScenarioGateway.Result(400, failure("recordingId or requestId is required"));
        var callback = openHistory;
        if (callback == null) return new ScenarioGateway.Result(200, failure("Open ReDebug in IDEA first"));
        request.result().completeOnTimeout(failure("IDEA navigation timed out"), 15, TimeUnit.SECONDS);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (request.result().isDone()) return;
            if (project.isDisposed() || callback != openHistory) request.fail("ReDebug window closed");
            else try { callback.accept(request); }
            catch (RuntimeException error) { request.fail(error.getMessage()); }
        });
        return new ScenarioGateway.Result(200, request.result().join());
    }

    void navigate(OpenBackendRequest request, RequestTrace trace, java.util.function.LongConsumer jump, java.util.function.BooleanSupplier current) {
        if (request.result().isDone()) return;
        CompletableFuture.runAsync(() -> resolve(request, trace, jump, current), AppExecutorUtil.getAppExecutorService())
            .exceptionally(error -> { request.fail(error.getMessage()); return null; });
    }

    record Target(CallNode call, FrameSnapshot frame) {}

    static Target target(RequestTrace trace, boolean originalEntry) {
        if (!originalEntry) {
            var controller = trace.calls.values().stream()
                .filter(call -> call.className != null && call.className.endsWith("Controller")
                    && !call.methodName.startsWith("<") && !call.methodName.startsWith("lambda$"))
                .sorted(java.util.Comparator.comparingLong(call -> call.startSequence))
                .map(call -> targetFor(trace, call))
                .filter(target -> target.frame() != null).findFirst();
            if (controller.isPresent()) return controller.get();
        }
        return trace.roots().stream().findFirst().map(call -> targetFor(trace, call)).orElse(null);
    }

    private static Target targetFor(RequestTrace trace, CallNode call) {
        return new Target(call, trace.frames.getOrDefault(call.callId, java.util.List.of()).stream()
            .filter(frame -> frame.line > 0).findFirst().orElse(null));
    }

    static Target writeTarget(RequestTrace trace,long callId,long sequence) {
        var call = trace.calls.get(callId);
        if (call == null) return null;
        return trace.frames.getOrDefault(callId,java.util.List.of()).stream()
            .filter(f -> f.line > 0 && f.snapshotId <= sequence && f.callId == callId)
            .max(java.util.Comparator.comparingLong(f -> f.snapshotId)).map(f -> new Target(call,f)).orElse(null);
    }

    private void resolve(OpenBackendRequest request, RequestTrace trace, java.util.function.LongConsumer jump, java.util.function.BooleanSupplier current) {
        if (request.result().isDone()) return;
        Target target = request.callId() == 0 ? target(trace, request.originalEntry())
            : writeTarget(trace,request.callId(),request.sequence());
        if (target == null) { request.fail("No recorded Java calls"); return; }
        CallNode entry = target.call();
        int line = target.frame() == null ? 0 : target.frame().line;
        ReadAction.nonBlocking(() -> new SourceResolver(project).resolveSafely(entry, line))
            .expireWith(project)
            .finishOnUiThread(com.intellij.openapi.application.ModalityState.NON_MODAL, location -> {
                if (request.result().isDone()) return;
                if (!current.getAsBoolean()) { request.fail("Recording changed"); return; }
                var descriptor = location.descriptor();
                if (descriptor == null) { request.fail(location.message()); return; }
                var editor = FileEditorManager.getInstance(project).openTextEditor(descriptor, true);
                if (editor == null) { request.fail("Cannot open source editor"); return; }
                JsonObject result = new JsonObject();
                if (target.frame() != null) {
                    jump.accept(target.frame().snapshotId);
                    result.addProperty("snapshotId", target.frame().snapshotId);
                }
                result.addProperty("opened", true);
                result.addProperty("class", entry.className);
                result.addProperty("method", entry.methodName);
                result.addProperty("file", descriptor.getFile().getPath());
                result.addProperty("line", editor.getCaretModel().getLogicalPosition().line + 1);
                result.addProperty("message", location.message() == null ? "" : location.message());
                request.result().complete(result);
            }).submit(AppExecutorUtil.getAppExecutorService()).onError(error -> request.fail(error.getMessage()));
    }

    private static String string(JsonObject body, String key) {
        return body.has(key) && body.get(key).isJsonPrimitive() ? body.get(key).getAsString() : "";
    }

    private static JsonObject failure(String message) {
        JsonObject result = new JsonObject();
        result.addProperty("opened", false);
        result.addProperty("error", message == null ? "Navigation failed" : message);
        return result;
    }
}
