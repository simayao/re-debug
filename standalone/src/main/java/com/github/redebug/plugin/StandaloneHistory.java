package com.github.redebug.plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Stable, IDEA-free view over the existing recording parser and snapshot index. */
public final class StandaloneHistory {
    public record Call(long id, long parentId, String className, String method, String descriptor,
                       long durationNanos, boolean failed, String failureMessage) {
        @Override public String toString() { return className + "." + method + "  #" + id + (failed ? "  [异常]" : ""); }
    }
    public record Snapshot(long id, long callId, int line, long offsetNanos) {
        @Override public String toString() { return "#" + id + "  " + (line < 0 ? "方法入口" : "行 " + line); }
    }
    public record Variable(String name, String json) { }
    private final RequestTrace trace;
    private final HistoryIndex index;

    private StandaloneHistory(RequestTrace trace) { this.trace = trace; this.index = new HistoryIndex(trace); }
    public static StandaloneHistory open(Path directory) throws IOException { return new StandaloneHistory(new RecordingRepository().open(directory)); }
    public List<String> diagnostics() { return trace.diagnostics; }
    public List<Call> calls() {
        return trace.calls.values().stream().map(c -> new Call(c.callId, c.parentCallId, c.className, c.methodName,
            c.descriptor, c.durationNanos, c.failed, c.failureMessage)).toList();
    }
    public int snapshotCount() { return index.all.size(); }
    public List<Snapshot> snapshots(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid page");
        int from = Math.min(offset, index.all.size());
        int end = (int) Math.min((long) index.all.size(), (long) from + limit);
        return index.all.subList(from, end).stream().map(s -> new Snapshot(s.snapshotId, s.callId, s.line, s.offsetNanos)).toList();
    }
    public record Position(Snapshot snapshot, int index) { }
    public record SourceReference(String className, String relativePath, String fingerprint, int line) { }
    public Position position(long id, int delta) {
        FrameSnapshot frame = index.get(id);
        if (frame == null) throw new IllegalArgumentException("Snapshot not found: " + id);
        int position = java.util.Collections.binarySearch(index.all, frame, java.util.Comparator.comparingLong(value -> value.snapshotId));
        if (position < 0) throw new IllegalArgumentException("Snapshot metadata unavailable: " + id);
        int next = Math.max(0, Math.min(index.all.size() - 1, position + Integer.signum(delta)));
        FrameSnapshot selected = index.all.get(next);
        return new Position(new Snapshot(selected.snapshotId, selected.callId, selected.line, selected.offsetNanos), next);
    }
    public SourceReference sourceReference(long snapshotId) {
        FrameSnapshot frame = index.get(snapshotId);
        if (frame == null) throw new IllegalArgumentException("Snapshot not found: " + snapshotId);
        CallNode call = trace.calls.get(frame.callId);
        if (call == null) throw new IllegalArgumentException("Call for snapshot is missing");
        return new SourceReference(call.className, call.sourcePath, call.sourceHash, frame.line);
    }
    public List<Variable> variables(long snapshotId) {
        FrameSnapshot frame = index.get(snapshotId);
        if (frame == null) throw new IllegalArgumentException("Snapshot not found: " + snapshotId);
        return frame.variables.stream().map(v -> new Variable(v.name, v.value == null ? "null" : v.value.toString())).toList();
    }
    public List<Long> stack(long snapshotId) {
        FrameSnapshot frame = index.get(snapshotId);
        if (frame == null) throw new IllegalArgumentException("Snapshot not found: " + snapshotId);
        return index.stack(frame).stream().map(layer -> layer.callId).toList();
    }
}
