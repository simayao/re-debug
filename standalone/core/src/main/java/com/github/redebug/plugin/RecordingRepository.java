package com.github.redebug.plugin;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Opens local data only; corruption is reported alongside the usable history. */
final class RecordingRepository {
    RequestTrace open(Path directory) throws IOException {
        if (!Files.isRegularFile(directory.resolve("recording.json"))) return openV1(directory);
        JsonObject manifest;
        try (Reader reader = Files.newBufferedReader(directory.resolve("recording.json"), StandardCharsets.UTF_8)) {
            manifest = JsonParser.parseReader(reader).getAsJsonObject();
            JsonElement schema = manifest.get("schemaVersion");
            if (schema == null || !schema.isJsonPrimitive() || !schema.getAsJsonPrimitive().isNumber()
                || !"2".equals(schema.getAsString())) {
                throw new IOException("Unsupported recording schema: " + manifest.get("schemaVersion"));
            }
        } catch (RuntimeException exception) { throw new IOException("Invalid recording manifest", exception); }
        List<String> diagnostics = new Diagnostics();
        if (manifest.has("truncated") && manifest.get("truncated").getAsBoolean())
            diagnostics.add("Capture truncated: " + string(manifest, "truncationReason", "unknown"));
        Path metadata = directory.resolve("metadata.properties");
        if (Files.isRegularFile(metadata)) {
            Properties properties = new Properties();
            try (InputStream input = Files.newInputStream(metadata)) { properties.load(input); }
            if (Boolean.parseBoolean(properties.getProperty("trace.truncated", "false"))) {
                diagnostics.add("Capture truncated: " + properties.getProperty("trace.truncation.reason", "unknown"));
            }
        }
        return openV2(directory, diagnostics);
    }

    private RequestTrace openV2(Path directory, List<String> diagnostics) throws IOException {
        Map<Long, CallNode> calls = new LinkedHashMap<>();
        readJsonLines(directory.resolve("calls.jsonl"), diagnostics, json -> {
            long callId = number(json, "callId", 0);
            String kind = string(json, "kind", "");
            if (callId <= 0) throw new IllegalArgumentException("invalid callId");
            if ("CALL_START".equals(kind)) {
                if (calls.containsKey(callId)) { diagnostics.add("Duplicate call ID #" + callId); return; }
                calls.put(callId, new CallNode(callId, number(json, "parentCallId", 0),
                    string(json, "className", "?"), string(json, "methodName", "?"),
                    string(json, "descriptor", ""), string(json, "threadName", ""),
                    number(json, "threadId", 0), number(json, "sequence", callId)));
            } else if ("CALL_END".equals(kind) || "CALL_THROW".equals(kind)) {
                CallNode call = calls.get(callId);
                if (call == null) { diagnostics.add("End event references missing call #" + callId); return; }
                call.durationNanos = number(json, "durationNanos", 0);
                call.endSequence = number(json, "sequence", 0);
                call.failed = "CALL_THROW".equals(kind);
                call.failureMessage = string(json, "failureMessage", "");
            } else throw new IllegalArgumentException("unknown call event " + kind);
        });
        link(calls, diagnostics);
        Path sources = directory.resolve("source-files.properties");
        try {
            if (Files.isRegularFile(sources) && Files.size(sources) <= 64 * 1024) {
                Properties index = new Properties();
                try (InputStream input = Files.newInputStream(sources)) { index.load(input); }
                for (CallNode call : calls.values()) {
                    String topLevel = call.className.split("\\$")[0];
                    call.sourceHash = index.getProperty("hash." + topLevel, "");
                    call.sourcePath = index.getProperty("path." + topLevel, "");
                }
                if (Boolean.parseBoolean(index.getProperty("source.index.truncated"))) diagnostics.add("Launch source fingerprint index is partial");
            }
        } catch (IOException | RuntimeException invalid) { diagnostics.add("Launch source fingerprints unavailable or invalid"); }
        Map<Long, List<FrameSnapshot>> frames = new LinkedHashMap<>();
        Set<Long> ids = new HashSet<>();
        SnapshotVariables.Cache cache = new SnapshotVariables.Cache(directory.resolve("snapshots.jsonl"));
        byte[] sourceDigest = null;
        try { sourceDigest = SnapshotIndexCache.fingerprint(directory.resolve("snapshots.jsonl")); }
        catch (IOException unavailable) { /* Normal parser reports missing data. */ }
        Map<Long, List<FrameSnapshot>> cached = sourceDigest == null ? null : SnapshotIndexCache.load(directory, sourceDigest, cache);
        if (cached != null) {
            ((PagedFrames) cached).validateReferences(calls, diagnostics);
            return new RequestTrace(directory, 2, calls, cached, diagnostics);
        }
        int diagnosticsBefore = diagnostics.size();
        readSnapshotLines(directory.resolve("snapshots.jsonl"), diagnostics, (json, offset, row) -> {
            long callId = number(json, "callId", 0);
            long snapshotId = number(json, "snapshotId", 0);
            if (snapshotId <= 0) throw new IllegalArgumentException("invalid snapshotId");
            List<Long> stack = new ArrayList<>();
            JsonArray stackJson = json.has("stack") ? json.getAsJsonArray("stack") : new JsonArray();
            for (JsonElement element : stackJson) stack.add(element.getAsLong());
            JsonArray variables = json.has("variables") ? json.getAsJsonArray("variables") : new JsonArray();
            for (JsonElement element : variables) {
                JsonObject variable = element.getAsJsonObject();
                string(variable, "name", "?"); // Validate metadata now; defer retaining value trees until inspection.
            }
            List<CapturedValue> values = new SnapshotVariables(cache, offset, row, variables.size());
            FrameSnapshot frame = new FrameSnapshot(snapshotId, callId,
                (int) number(json, "line", -1), number(json, "offsetNanos", 0), stack, values);
            if (!ids.add(snapshotId)) { diagnostics.add("Duplicate snapshot ID #" + snapshotId); return; }
            if (!calls.containsKey(callId)) diagnostics.add("Snapshot #" + snapshotId + " references missing call #" + callId);
            for (Long id : stack) if (!calls.containsKey(id)) diagnostics.add("Snapshot #" + snapshotId + " has missing stack call #" + id);
            frames.computeIfAbsent(callId, ignored -> new ArrayList<>()).add(frame);
        });
        if (sourceDigest != null && diagnostics.size() == diagnosticsBefore) {
            SnapshotIndexCache.save(directory, sourceDigest, frames);
            Map<Long, List<FrameSnapshot>> paged = SnapshotIndexCache.load(directory, sourceDigest, cache);
            if (paged != null) return new RequestTrace(directory, 2, calls, paged, diagnostics);
        }
        return new RequestTrace(directory, 2, calls, frames, diagnostics);
    }

    private RequestTrace openV1(Path directory) throws IOException {
        List<String> diagnostics = new Diagnostics();
        diagnostics.add("Legacy v1: method trace only; no recorded line snapshots or variables.");
        Map<Long, CallNode> calls = new LinkedHashMap<>();
        Map<Long, Deque<Long>> stacks = new LinkedHashMap<>();
        final long[] next = {1};
        readJsonLines(directory.resolve("trace.jsonl"), diagnostics, json -> {
            String kind = string(json, "kind", "");
            long threadId = number(json, "threadId", 0);
            Deque<Long> stack = stacks.computeIfAbsent(threadId, ignored -> new ArrayDeque<>());
            if ("ENTER".equals(kind)) {
                long id = next[0]++;
                long parent = stack.isEmpty() ? 0 : stack.peekLast();
                calls.put(id, new CallNode(id, parent, string(json, "className", "?"),
                    string(json, "methodName", "?"), string(json, "descriptor", ""),
                    string(json, "threadName", ""), threadId, id));
                stack.addLast(id);
            } else if (!stack.isEmpty()) {
                CallNode call = calls.get(stack.removeLast());
                call.durationNanos = number(json, "durationNanos", 0);
                call.failed = "THROW".equals(kind);
                call.failureMessage = string(json, "failureMessage", "");
            }
        });
        link(calls, diagnostics);
        return new RequestTrace(directory, 1, calls, Map.of(), diagnostics);
    }

    private static void link(Map<Long, CallNode> calls, List<String> diagnostics) {
        // Each node has at most one parent; detect cycles once, then break them for safe graph layout.
        Set<Long> done = new HashSet<>();
        Set<Long> broken = new HashSet<>();
        for (CallNode call : calls.values()) {
            HistoryIndex.checkCancelled();
            Set<Long> path = new HashSet<>();
            CallNode cursor = call;
            while (cursor != null && !done.contains(cursor.callId)) {
                if (!path.add(cursor.callId)) {
                    broken.add(cursor.callId);
                    diagnostics.add("Cyclic call ancestry at #" + cursor.callId);
                    break;
                }
                cursor = calls.get(cursor.parentCallId);
            }
            done.addAll(path);
        }
        for (CallNode call : calls.values()) {
            CallNode parent = calls.get(call.parentCallId);
            if (parent != null && !broken.contains(call.callId)) parent.children.add(call.callId);
            else if (call.parentCallId != 0 && parent == null) diagnostics.add("Missing parent #" + call.parentCallId + " of call #" + call.callId);
            if (call.threadId == 0) diagnostics.add("Thread ID unknown for call #" + call.callId);
        }
    }

    private static void readJsonLines(Path path, List<String> diagnostics, JsonConsumer consumer) throws IOException {
        if (!Files.isRegularFile(path)) { diagnostics.add("Missing file: " + path.getFileName()); return; }
        int corrupt = 0;
        int firstCorrupt = 0;
        int lineNumber = 0;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                HistoryIndex.checkCancelled();
                lineNumber++;
                try { consumer.accept(JsonParser.parseString(line).getAsJsonObject()); }
                catch (RuntimeException exception) { if (corrupt++ == 0) firstCorrupt = lineNumber; }
            }
        }
        if (corrupt > 0) diagnostics.add(path.getFileName() + ": " + corrupt + " corrupt row(s), first at line " + firstCorrupt);
    }

    private static long number(JsonObject value, String name, long fallback) {
        return value.has(name) ? value.get(name).getAsLong() : fallback;
    }
    private static String string(JsonObject value, String name, String fallback) {
        return value.has(name) && !value.get(name).isJsonNull() ? value.get(name).getAsString() : fallback;
    }
    private static final class Diagnostics extends ArrayList<String> {
        private int omitted;
        @Override public boolean add(String value) {
            if (size() < 200) return super.add(value);
            String summary = "Additional diagnostics omitted: " + ++omitted;
            if (size() == 200) return super.add(summary);
            set(200, summary); return true;
        }
    }
    private interface JsonConsumer { void accept(JsonObject value); }

    private static void readSnapshotLines(Path path, List<String> diagnostics, SnapshotConsumer consumer) throws IOException {
        if (!Files.isRegularFile(path)) { diagnostics.add("Missing file: " + path.getFileName()); return; }
        int corrupt = 0, first = 0, line = 0;
        long offset = 0;
        try (InputStream input = new BufferedInputStream(Files.newInputStream(path))) {
            ByteArrayOutputStream row = new ByteArrayOutputStream();
            int next;
            boolean oversized = false;
            long start = 0;
            while ((next = input.read()) != -1) {
                offset++;
                if ((offset & 8191) == 0) HistoryIndex.checkCancelled();
                if (next != '\n') {
                    if (row.size() < 2 * 1024 * 1024) row.write(next); else oversized = true;
                    continue;
                }
                line++;
                try {
                    if (oversized) throw new IllegalArgumentException("Snapshot row exceeds 2 MiB");
                    byte[] bytes = row.toByteArray();
                    consumer.accept(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject(), start, bytes);
                } catch (RuntimeException invalid) {
                    HistoryIndex.checkCancelled(); if (corrupt++ == 0) first = line;
                }
                row.reset(); oversized = false; start = offset;
            }
            if (row.size() > 0 || oversized) {
                line++;
                try {
                    if (oversized) throw new IllegalArgumentException("Snapshot row exceeds 2 MiB");
                    byte[] bytes = row.toByteArray();
                    consumer.accept(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject(), start, bytes);
                } catch (RuntimeException invalid) { HistoryIndex.checkCancelled(); if (corrupt++ == 0) first = line; }
            }
        }
        if (corrupt > 0) diagnostics.add(path.getFileName() + ": " + corrupt + " corrupt row(s), first at line " + first);
    }
    private interface SnapshotConsumer { void accept(JsonObject value, long offset, byte[] row); }
}
