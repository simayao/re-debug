package com.github.redebug.plugin;

import java.util.*;

/** Time cursor and inspected stack layer are deliberately independent. */
final class HistorySession {
    static HistorySession load(java.nio.file.Path directory) throws java.io.IOException {
        return new HistorySession(new HistoryIndex(new RecordingRepository().open(directory)));
    }
    enum Scope { REQUEST, THREAD, CALL }
    final HistoryIndex index;
    private FrameSnapshot cursor;
    private long observedCallId;
    private Scope scope = Scope.REQUEST;
    private long scopeKey;
    private String filter = "";
    private int line = -1;
    private List<FrameSnapshot> visible;
    private final Deque<Long> back = new ArrayDeque<>();

    HistorySession(HistoryIndex index) {
        this.index = index;
        visible = index.all;
        if (!visible.isEmpty()) select(visible.get(0), false);
    }

    HistorySession copy() {
        HistorySession copy = new HistorySession(index);
        copy.cursor = cursor; copy.observedCallId = observedCallId; copy.scope = scope;
        copy.scopeKey = scopeKey; copy.filter = filter; copy.line = line;
        copy.visible = visible; copy.back.addAll(back);
        return copy;
    }

    FrameSnapshot cursor() { return cursor; }
    long observedCallId() { return observedCallId; }
    Scope scope() { return scope; }
    String filterText() { return filter; }
    int sourceLine() { return line; }
    List<FrameSnapshot> visible() { return visible; }
    FrameSnapshot observedSnapshot() {
        return cursor == null ? null : index.atOrBefore(observedCallId, cursor.snapshotId);
    }

    boolean jump(long id) {
        FrameSnapshot frame = index.get(id);
        if (frame == null) return false;
        if (!visible.contains(frame)) { scope = Scope.REQUEST; filter = ""; line = -1; visible = index.all; }
        select(frame, true);
        return true;
    }

    void select(FrameSnapshot frame) {
        if (frame != null && index.get(frame.snapshotId) == frame) select(frame, true);
    }

    private void select(FrameSnapshot frame, boolean remember) {
        if (remember && cursor != null && cursor != frame) back.push(cursor.snapshotId);
        cursor = frame;
        observedCallId = frame.callId;
    }

    boolean observe(long callId) {
        if (index.stack(cursor).stream().noneMatch(layer -> layer.callId == callId)) return false;
        observedCallId = callId;
        return true;
    }

    boolean selectCall(long callId) {
        List<FrameSnapshot> frames = index.call(callId);
        if (!frames.isEmpty()) return jump(frames.get(0).snapshotId);
        cursor = null; observedCallId = callId;
        return false;
    }

    void setScope(Scope value) {
        scope = value;
        CallNode executing = cursor == null ? null : index.trace.calls.get(cursor.callId);
        scopeKey = value == Scope.CALL ? observedCallId : executing == null ? 0 : executing.threadId;
        rebuild();
    }

    void filter(String text, int sourceLine) {
        filter = text.trim().toLowerCase(Locale.ROOT); line = sourceLine; rebuild();
    }

    private void rebuild() {
        List<FrameSnapshot> base = scope == Scope.REQUEST ? index.all
            : scope == Scope.CALL ? index.call(scopeKey) : index.thread(scopeKey);
        if (filter.isEmpty() && line < 0) { visible = base; return; }
        List<FrameSnapshot> result = new ArrayList<>();
        for (FrameSnapshot frame : base) {
            HistoryIndex.checkCancelled();
            CallNode call = index.trace.calls.get(frame.callId);
            String name = call == null ? "" : call.className + "." + call.methodName;
            if ((line < 0 || frame.line == line) && name.toLowerCase(Locale.ROOT).contains(filter)) result.add(frame);
        }
        visible = List.copyOf(result);
    }

    void move(int delta) {
        if (visible.isEmpty()) return;
        int position = cursor == null ? -1 : Collections.binarySearch(visible, cursor,
            Comparator.comparingLong(frame -> frame.snapshotId));
        if (position < 0) {
            int insertion = -position - 1;
            position = delta < 0 ? insertion - 1 : insertion;
        } else position += delta;
        select(visible.get(Math.max(0, Math.min(visible.size() - 1, position))), true);
    }
    void first() { if (!visible.isEmpty()) select(visible.get(0), true); }
    void last() { if (!visible.isEmpty()) select(visible.get(visible.size() - 1), true); }
    void back() { if (!back.isEmpty()) { long id = back.pop(); jumpWithoutHistory(id); } }
    private void jumpWithoutHistory(long id) {
        FrameSnapshot frame = index.get(id);
        if (frame != null) {
            if (!visible.contains(frame)) { scope = Scope.REQUEST; filter = ""; line = -1; visible = index.all; }
            select(frame, false);
        }
    }
}
