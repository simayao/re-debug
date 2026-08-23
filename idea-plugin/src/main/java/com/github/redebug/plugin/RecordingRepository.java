package com.github.redebug.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Version-independent seam for opening historical request recordings. */
final class RecordingRepository {
    RequestTrace open(Path directory) throws IOException {
        if (Files.isRegularFile(directory.resolve("recording.json"))) return openV2(directory);
        return openV1(directory);
    }

    private RequestTrace openV2(Path directory) throws IOException {
        Map<Long, CallNode> calls = new LinkedHashMap<Long, CallNode>();
        readJsonLines(directory.resolve("calls.jsonl"), json -> {
            long callId = number(json, "callId", 0L);
            String kind = string(json, "kind", "");
            if ("CALL_START".equals(kind)) {
                calls.put(callId, new CallNode(callId, number(json, "parentCallId", 0L),
                    string(json, "className", "?"), string(json, "methodName", "?"),
                    string(json, "descriptor", ""), string(json, "threadName", "")));
            } else {
                CallNode call = calls.get(callId);
                if (call != null) {
                    call.durationNanos = number(json, "durationNanos", 0L);
                    call.failed = "CALL_THROW".equals(kind);
                    call.failureMessage = string(json, "failureMessage", "");
                }
            }
        });
        link(calls);

        Map<Long, List<FrameSnapshot>> frames = new LinkedHashMap<Long, List<FrameSnapshot>>();
        readJsonLines(directory.resolve("snapshots.jsonl"), json -> {
            long callId = number(json, "callId", 0L);
            List<Long> stack = new ArrayList<Long>();
            JsonArray stackJson = json.has("stack") ? json.getAsJsonArray("stack") : new JsonArray();
            for (JsonElement element : stackJson) stack.add(element.getAsLong());
            List<CapturedValue> values = new ArrayList<CapturedValue>();
            JsonArray variables = json.has("variables") ? json.getAsJsonArray("variables") : new JsonArray();
            for (JsonElement element : variables) {
                JsonObject variable = element.getAsJsonObject();
                values.add(new CapturedValue(string(variable, "name", "?"), variable.get("value")));
            }
            frames.computeIfAbsent(callId, ignored -> new ArrayList<FrameSnapshot>()).add(
                new FrameSnapshot(number(json, "snapshotId", 0L), callId,
                    (int) number(json, "line", -1L), number(json, "offsetNanos", 0L), stack, values));
        });
        return new RequestTrace(directory, 2, calls, frames);
    }

    private RequestTrace openV1(Path directory) throws IOException {
        Map<Long, CallNode> calls = new LinkedHashMap<Long, CallNode>();
        Map<Long, List<FrameSnapshot>> frames = new LinkedHashMap<Long, List<FrameSnapshot>>();
        Map<Long, Deque<Long>> stacks = new LinkedHashMap<Long, Deque<Long>>();
        final long[] next = { 1L };
        readJsonLines(directory.resolve("trace.jsonl"), json -> {
            String kind = string(json, "kind", "");
            long threadId = number(json, "threadId", 0L);
            Deque<Long> stack = stacks.computeIfAbsent(threadId, ignored -> new ArrayDeque<Long>());
            if ("ENTER".equals(kind)) {
                long id = next[0]++;
                long parent = stack.isEmpty() ? 0L : stack.peekLast();
                CallNode call = new CallNode(id, parent, string(json, "className", "?"),
                    string(json, "methodName", "?"), string(json, "descriptor", ""),
                    string(json, "threadName", ""));
                calls.put(id, call); stack.addLast(id);
            } else if (!stack.isEmpty()) {
                CallNode call = calls.get(stack.removeLast());
                call.durationNanos = number(json, "durationNanos", 0L);
                call.failed = "THROW".equals(kind);
                call.failureMessage = string(json, "failureMessage", "");
            }
        });
        link(calls);
        return new RequestTrace(directory, 1, calls, frames);
    }

    private static void link(Map<Long, CallNode> calls) {
        for (CallNode call : calls.values()) {
            CallNode parent = calls.get(call.parentCallId);
            if (parent != null) parent.children.add(call.callId);
        }
    }

    private static void readJsonLines(Path path, JsonConsumer consumer) throws IOException {
        if (!Files.isRegularFile(path)) return;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                try { consumer.accept(JsonParser.parseString(line).getAsJsonObject()); }
                catch (RuntimeException ignored) { /* isolate corrupt or partially copied records */ }
            }
        }
    }

    private static long number(JsonObject value, String name, long fallback) {
        return value.has(name) ? value.get(name).getAsLong() : fallback;
    }
    private static String string(JsonObject value, String name, String fallback) {
        return value.has(name) && !value.get(name).isJsonNull() ? value.get(name).getAsString() : fallback;
    }
    private interface JsonConsumer { void accept(JsonObject value); }
}
