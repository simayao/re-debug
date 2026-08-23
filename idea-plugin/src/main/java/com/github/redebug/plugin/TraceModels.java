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

    RequestTrace(Path directory, int schemaVersion, Map<Long, CallNode> calls,
                 Map<Long, List<FrameSnapshot>> frames) {
        this.directory = directory;
        this.schemaVersion = schemaVersion;
        this.calls = Collections.unmodifiableMap(new LinkedHashMap<Long, CallNode>(calls));
        Map<Long, List<FrameSnapshot>> copy = new LinkedHashMap<Long, List<FrameSnapshot>>();
        for (Map.Entry<Long, List<FrameSnapshot>> entry : frames.entrySet()) {
            copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<FrameSnapshot>(entry.getValue())));
        }
        this.frames = Collections.unmodifiableMap(copy);
    }

    List<CallNode> roots() {
        List<CallNode> roots = new ArrayList<CallNode>();
        for (CallNode call : calls.values()) if (call.parentCallId == 0L || !calls.containsKey(call.parentCallId)) roots.add(call);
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
    long durationNanos;
    boolean failed;
    String failureMessage = "";
    final List<Long> children = new ArrayList<Long>();

    CallNode(long callId, long parentCallId, String className, String methodName,
             String descriptor, String threadName) {
        this.callId = callId;
        this.parentCallId = parentCallId;
        this.className = className;
        this.methodName = methodName;
        this.descriptor = descriptor;
        this.threadName = threadName;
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

    FrameSnapshot(long snapshotId, long callId, int line, long offsetNanos,
                  List<Long> stack, List<CapturedValue> variables) {
        this.snapshotId = snapshotId;
        this.callId = callId;
        this.line = line;
        this.offsetNanos = offsetNanos;
        this.stack = stack;
        this.variables = variables;
    }

    @Override public String toString() { return line < 0 ? "method entry" : "line " + line; }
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
