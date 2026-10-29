package com.github.redebug.plugin;

import com.google.gson.JsonElement;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class RequestTrace {
    final Path directory;
    final int schemaVersion;
    final Map<Long, CallNode> calls;
    final Map<Long, List<FrameSnapshot>> frames;
    final List<String> diagnostics;
    final PagedFrames pagedFrames;

    RequestTrace(Path directory, int schemaVersion, Map<Long, CallNode> calls,
                 Map<Long, List<FrameSnapshot>> frames) {
        this(directory, schemaVersion, calls, frames, Collections.emptyList());
    }

    RequestTrace(Path directory, int schemaVersion, Map<Long, CallNode> calls,
                 Map<Long, List<FrameSnapshot>> frames, List<String> diagnostics) {
        this.diagnostics = List.copyOf(diagnostics);
        this.directory = directory;
        this.schemaVersion = schemaVersion;
        this.calls = Collections.unmodifiableMap(new LinkedHashMap<Long, CallNode>(calls));
        this.pagedFrames = frames instanceof PagedFrames paged ? paged : null;
        if (pagedFrames != null) { this.frames = pagedFrames; return; }
        Map<Long, List<FrameSnapshot>> copy = new LinkedHashMap<Long, List<FrameSnapshot>>();
        for (Map.Entry<Long, List<FrameSnapshot>> entry : frames.entrySet()) {
            copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<FrameSnapshot>(entry.getValue())));
        }
        this.frames = Collections.unmodifiableMap(copy);
    }

    List<CallNode> roots() {
        List<CallNode> roots = new ArrayList<>();
        java.util.Set<Long> linked = new java.util.HashSet<>();
        for (CallNode call : calls.values()) linked.addAll(call.children);
        for (CallNode call : calls.values()) if (!linked.contains(call.callId)) roots.add(call);
        return roots;
    }
}

final class CallNode {
    final long callId;
    final long parentCallId;
    final String className;
    final String methodName;
    final String descriptor;
    final String threadName;
    final long threadId;
    long startSequence;
    long endSequence;
    long durationNanos;
    boolean failed;
    String failureMessage = "";
    String sourceHash = "";
    String sourcePath = "";
    final List<Long> children = new ArrayList<Long>();

    CallNode(long callId, long parentCallId, String className, String methodName,
             String descriptor, String threadName) {
        this(callId, parentCallId, className, methodName, descriptor, threadName, 0L, callId);
    }

    CallNode(long callId, long parentCallId, String className, String methodName,
             String descriptor, String threadName, long threadId, long startSequence) {
        this.threadId = threadId;
        this.startSequence = startSequence;
        this.callId = callId;
        this.parentCallId = parentCallId;
        this.className = className;
        this.methodName = methodName;
        this.descriptor = descriptor;
        this.threadName = threadName;
    }

    String threadLabel() {
        return threadName + (threadId == 0 ? " [thread ID unknown]" : " #" + threadId);
    }

    boolean sameThread(CallNode other) {
        return other != null && threadId != 0 && threadId == other.threadId;
    }

    String label() {
        int separator = className.lastIndexOf('.');
        return (separator < 0 ? className : className.substring(separator + 1)) + "." + methodName;
    }
}

final class FrameSnapshot {
    final long snapshotId;
    final long callId;
    final int line;
    final long offsetNanos;
    final List<Long> stack;
    final List<CapturedValue> variables;
    final Object sourceIdentity;
    final boolean metadataAvailable;

    FrameSnapshot(long snapshotId, long callId, int line, long offsetNanos,
                  List<Long> stack, List<CapturedValue> variables) {
        this(snapshotId, callId, line, offsetNanos, stack, variables, null);
    }

    FrameSnapshot(long snapshotId, long callId, int line, long offsetNanos,
                  List<Long> stack, List<CapturedValue> variables, Object sourceIdentity) {
        this(snapshotId, callId, line, offsetNanos, stack, variables, sourceIdentity, true);
    }

    FrameSnapshot(long snapshotId, long callId, int line, long offsetNanos,
                  List<Long> stack, List<CapturedValue> variables, Object sourceIdentity, boolean metadataAvailable) {
        this.metadataAvailable = metadataAvailable;
        this.sourceIdentity = sourceIdentity;
        this.snapshotId = snapshotId;
        this.callId = callId;
        this.line = line;
        this.offsetNanos = offsetNanos;
        this.stack = List.copyOf(stack);
        this.variables = variables instanceof SnapshotVariables ? variables : List.copyOf(variables);
    }

    @Override public String toString() { return !metadataAvailable ? ReDebugBundle.message("Snapshot metadata unavailable") : line < 0 ? ReDebugBundle.message("method entry") : ReDebugBundle.message("line %s", line); }
}

final class CapturedValue {
    final String name;
    final JsonElement value;
    CapturedValue(String name, JsonElement value) { this.name = name; this.value = value; }
    @Override public String toString() { return name + " = " + compact(value); }
    private static String compact(JsonElement value) {
        String text = value == null ? "null" : value.toString();
        return text.length() <= 240 ? text : text.substring(0, 240) + "…";
    }
}
