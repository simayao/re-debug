package com.github.redebug.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

final class IdeaRecordingTools {
    private final RecordingSummaryCache cache = new RecordingSummaryCache();

    JsonElement call(Path root, String tool, JsonObject args) throws IOException {
        if (tool.equals("idea_recording_list")) {
            JsonArray result = new JsonArray();
            for (RecordingSummary summary : cache.load(root)) {
                if (matches(args, "service", summary.serviceName())
                        && matches(args, "method", summary.method())
                        && matches(args, "status", summary.metadata.getProperty("response.status", ""))
                        && matches(args, "requestId", summary.metadata.getProperty("debug.request.id", ""))
                        && matches(args, "path", requestPath(summary.url()))) {
                    result.add(metadata(summary));
                    if (result.size() == 50) break;
                }
            }
            return result;
        }
        String id = args.get("recording").getAsString();
        root = root.toAbsolutePath().normalize();
        Path directory = root.resolve(id).normalize();
        if (id.isBlank() || id.startsWith(".") || directory.getFileName() == null || !id.equals(directory.getFileName().toString())
                || !root.equals(directory.getParent())
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Unknown recording ID");
        }
        if (!Files.isRegularFile(directory.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(directory.resolve("metadata.properties"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Unknown recording ID");
        }
        try (var files = Files.list(directory)) {
            if (files.anyMatch(Files::isSymbolicLink)) throw new IOException("Recording contains symbolic links");
        }
        if (tool.equals("idea_recording_sql")) {
            ScenarioSql sql = ScenarioSql.read(directory);
            JsonObject summary = new JsonObject();
            JsonArray events = new JsonArray();
            for (var entry : sql.statements().stream().limit(100).toList()) {
                var event = new JsonObject();
                event.addProperty("callId", entry.callId());
                event.addProperty("offsetNanos", entry.offsetNanos());
                event.addProperty("group", entry.group());
                event.addProperty("failed", entry.failed());
                events.add(event);
            }
            summary.add("events", events);
            summary.addProperty("partial", sql.partial() || sql.statements().size() > events.size());
            return summary;
        }
        RecordingSummary summary = RecordingSummary.load(directory);
        RequestTrace trace = new RecordingRepository().open(directory);
        JsonObject result = metadata(summary);
        JsonArray diagnostics = new JsonArray();
        trace.diagnostics.stream().limit(20).forEach(diagnostics::add);
        result.add("diagnostics", diagnostics);
        if (tool.equals("idea_recording_summary")) {
            result.add("failures", calls(trace, RecordingAnalysis.failures(trace)));
            result.add("slowCalls", calls(trace, RecordingAnalysis.slowest(trace)));
            return result;
        }

        long snapshotId = Long.parseLong(args.get("snapshot").getAsString());
        FrameSnapshot frame = new HistoryIndex(trace).get(snapshotId);
        if (frame == null) throw new IllegalArgumentException("Unknown snapshot ID");
        result.addProperty("snapshot", Long.toString(snapshotId));
        result.addProperty("metadataAvailable", frame.metadataAvailable);
        result.addProperty("line", frame.line);
        CallNode owner = trace.calls.get(frame.callId);
        if (owner != null) result.add("call", callLocation(owner));
        JsonArray variables = new JsonArray();
        for (CapturedValue value : frame.variables.stream().limit(32).toList()) {
            variables.add(value.toString());
        }
        result.add("variablePreviews", variables);
        result.addProperty("additionalVariablesOmitted", frame.variables.size() > variables.size());
        return result;
    }

    private static JsonObject metadata(RecordingSummary summary) {
        JsonObject item = new JsonObject();
        item.addProperty("recording", summary.directory.getFileName().toString());
        item.addProperty("service", summary.serviceName());
        item.addProperty("method", summary.method());
        item.addProperty("path", requestPath(summary.url()));
        item.addProperty("status", summary.metadata.getProperty("response.status"));
        if (summary.metadata.containsKey("response.dispatch.status"))
            item.addProperty("dispatchStatus", summary.metadata.getProperty("response.dispatch.status"));
        item.addProperty("startedAt", summary.metadata.getProperty("started.at"));
        item.addProperty("requestId", summary.metadata.getProperty("debug.request.id"));
        return item;
    }

    private static JsonArray calls(RequestTrace trace, List<CallNode> calls) {
        JsonArray result = new JsonArray();
        for (CallNode call : calls.stream().limit(10).toList()) {
            JsonObject item = callLocation(call);
            item.addProperty("durationNanos", call.durationNanos);
            RecordingAnalysis.selfTime(trace, call).ifPresent(value -> item.addProperty("selfNanos", value));
            if (call.failed) item.addProperty("failure", call.failureMessage.substring(0, Math.min(512, call.failureMessage.length())));
            List<FrameSnapshot> frames = trace.frames.getOrDefault(call.callId, List.of());
            if (!frames.isEmpty()) {
                FrameSnapshot last = frames.get(frames.size() - 1);
                item.addProperty("lastSnapshot", Long.toString(last.snapshotId));
                item.addProperty("line", last.line);
            }
            result.add(item);
        }
        return result;
    }

    private static JsonObject callLocation(CallNode call) {
        JsonObject item = new JsonObject();
        item.addProperty("class", call.className);
        item.addProperty("method", call.methodName);
        item.addProperty("sourcePath", call.sourcePath);
        return item;
    }

    private static boolean matches(JsonObject args, String key, String actual) {
        return !args.has(key) || args.get(key).getAsString().equals(actual);
    }

    static String requestPath(String url) {
        try { return URI.create(url).getRawPath(); }
        catch (IllegalArgumentException invalid) { return ""; }
    }
}
