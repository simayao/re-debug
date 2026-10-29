package com.github.redebug.plugin;

import java.util.*;

/** Indexes recorded data only. No dependency on a running JVM or UI. */
final class HistoryIndex {
    final RequestTrace trace;
    final List<FrameSnapshot> all;
    private final Map<Long, FrameSnapshot> byId = new HashMap<>();
    private final Map<Long, List<FrameSnapshot>> byCall = new HashMap<>();
    private final Map<Long, List<FrameSnapshot>> byThread = new HashMap<>();

    HistoryIndex(RequestTrace trace) {
        this.trace = trace;
        if (trace.pagedFrames != null) {
            all = trace.pagedFrames.all;
            byCall.putAll(trace.frames);
            byThread.putAll(trace.pagedFrames.threads(trace.calls));
            return;
        }
        List<FrameSnapshot> ordered = new ArrayList<>();
        for (List<FrameSnapshot> frames : trace.frames.values()) ordered.addAll(frames);
        ordered.sort(Comparator.comparingLong(frame -> frame.snapshotId));
        for (FrameSnapshot frame : ordered) {
            checkCancelled();
            if (byId.putIfAbsent(frame.snapshotId, frame) != null) continue;
            byCall.computeIfAbsent(frame.callId, ignored -> new ArrayList<>()).add(frame);
            CallNode call = trace.calls.get(frame.callId);
            // Missing IDs must not merge unrelated unknown threads into one thread.
            if (call != null && call.threadId != 0) {
                byThread.computeIfAbsent(call.threadId, ignored -> new ArrayList<>()).add(frame);
            }
        }
        all = ordered.stream().filter(frame -> byId.get(frame.snapshotId) == frame).toList();
        byCall.replaceAll((key, value) -> List.copyOf(value));
        byThread.replaceAll((key, value) -> List.copyOf(value));
    }

    static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
    }

    FrameSnapshot get(long id) { return trace.pagedFrames == null ? byId.get(id) : trace.pagedFrames.find(id); }
    boolean owns(FrameSnapshot frame) { return trace.pagedFrames == null ? byId.get(frame.snapshotId) == frame : trace.pagedFrames.owns(frame); }
    List<FrameSnapshot> call(long id) { return byCall.getOrDefault(id, List.of()); }
    List<FrameSnapshot> thread(long id) { return byThread.getOrDefault(id, List.of()); }

    FrameSnapshot atOrBefore(long callId, long snapshotId) {
        List<FrameSnapshot> frames = call(callId);
        int low = 0, high = frames.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (frames.get(mid).snapshotId <= snapshotId) low = mid + 1;
            else high = mid;
        }
        return low == 0 ? null : frames.get(low - 1);
    }

    List<StackLayer> stack(FrameSnapshot cursor) {
        if (cursor == null) return List.of();
        List<StackLayer> result = new ArrayList<>();
        CallNode executing = trace.calls.get(cursor.callId);
        Set<Long> visited = new HashSet<>();
        // Expand parent links too: an async token only keeps the immediate origin in stack[].
        long id = cursor.callId;
        boolean origin = false;
        while (id != 0 && visited.add(id)) {
            CallNode call = trace.calls.get(id);
            if (call == null) { result.add(new StackLayer(id, null, "missing call", StackLayer.Relation.MISSING)); break; }
            boolean known = executing != null && executing.threadId != 0 && call.threadId != 0;
            if (known && !call.sameThread(executing)) origin = true;
            if (call.endSequence != 0 && call.endSequence < cursor.snapshotId) origin = true;
            String kind = id == cursor.callId ? "executing"
                : origin ? "async origin (causal)"
                : !known ? "thread relation unknown"
                : !cursor.stack.contains(id) ? "ancestor not in captured stack" : "stack";
            StackLayer.Relation relation = id == cursor.callId ? StackLayer.Relation.EXECUTING
                : origin ? StackLayer.Relation.ASYNC_ORIGIN
                : known && cursor.stack.contains(id) ? StackLayer.Relation.STACK : StackLayer.Relation.UNKNOWN;
            result.add(new StackLayer(id, call, kind, relation));
            id = call.parentCallId;
        }
        if (id != 0 && visited.contains(id) && !result.isEmpty()
            && result.get(result.size() - 1).call != null) {
            result.add(new StackLayer(id, null, "cyclic parent reference", StackLayer.Relation.MISSING));
        }
        // Keep references that cannot be reconstructed from a damaged parent chain visible.
        for (Long captured : cursor.stack) {
            if (visited.add(captured)) result.add(new StackLayer(captured, trace.calls.get(captured),
                "captured stack reference; parent chain incomplete", StackLayer.Relation.UNKNOWN));
        }
        return List.copyOf(result);
    }

    static final class StackLayer {
        enum Relation { EXECUTING, STACK, ASYNC_ORIGIN, UNKNOWN, MISSING }
        final long callId;
        final CallNode call;
        final String kind;
        final Relation relation;
        StackLayer(long callId, CallNode call, String kind, Relation relation) {
            this.callId = callId; this.call = call; this.kind = kind;
            this.relation = relation;
        }
        @Override public String toString() {
            return "#" + callId + " " + (call == null ? "[missing]" : call.label() + " · " + call.threadLabel())
                + " · " + ReDebugBundle.message(kind);
        }
    }
}
