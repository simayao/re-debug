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
        if (frame != null && index.owns(frame)) select(frame, true);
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
        List<Integer> matching = new ArrayList<>();
        for (int row = 0; row < base.size(); row++) {
            FrameSnapshot frame = base.get(row);
            HistoryIndex.checkCancelled();
            CallNode call = index.trace.calls.get(frame.callId);
            String name = call == null ? "" : call.className + "." + call.methodName;
            if ((line < 0 || frame.line == line) && name.toLowerCase(Locale.ROOT).contains(filter)) matching.add(row);
        }
        int[] positions = matching.stream().mapToInt(Integer::intValue).toArray();
        class Selection extends AbstractList<FrameSnapshot> implements RandomAccess {
            @Override public int size() { return positions.length; }
            @Override public FrameSnapshot get(int row) { return base.get(positions[Objects.checkIndex(row, positions.length)]); }
            @Override public boolean contains(Object candidate) {
                if (!(candidate instanceof FrameSnapshot frame) || !index.owns(frame)) return false;
                return Collections.binarySearch(this, frame, Comparator.comparingLong(value -> value.snapshotId)) >= 0;
            }
        }
        visible = new Selection();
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
    boolean nextChange(String variable) {
        FrameSnapshot baseline = observedSnapshot();
        if (baseline == null || variable.trim().isEmpty()) return false;
        String name = variable.trim();
        CapturedValue before = baseline.variables.stream().filter(value -> value.name.equals(name)).findFirst().orElse(null);
        if (before == null) return false;
        for (FrameSnapshot frame : index.call(observedCallId)) {
            HistoryIndex.checkCancelled();
            if (frame.snapshotId <= cursor.snapshotId) continue;
            CapturedValue after = frame.variables.stream().filter(value -> value.name.equals(name)).findFirst().orElse(null);
            if (after != null && !Objects.equals(before.value, after.value)) return jump(frame.snapshotId);
        }
        return false;
    }

    boolean stepOver() {
        if (cursor == null) return false;
        for (FrameSnapshot frame : index.call(cursor.callId)) {
            if (frame.snapshotId > cursor.snapshotId) return jump(frame.snapshotId);
        }
        return stepOut();
    }

    boolean stepOut() {
        if (cursor == null) return false;
        CallNode call = index.trace.calls.get(cursor.callId);
        CallNode parent = call == null ? null : index.trace.calls.get(call.parentCallId);
        if (parent == null || !call.sameThread(parent)) return false;
        for (FrameSnapshot frame : index.call(parent.callId)) {
            if (frame.snapshotId > cursor.snapshotId) return jump(frame.snapshotId);
        }
        return false;
    }

    boolean nextException() {
        long position = cursor == null ? 0 : cursor.snapshotId;
        CallNode failure = index.trace.calls.values().stream()
            .filter(call -> call.failed && call.endSequence > position
                && index.atOrBefore(call.callId, call.endSequence) != null
                && index.atOrBefore(call.callId, call.endSequence).snapshotId > position)
            .min(Comparator.comparingLong(call -> call.endSequence)).orElse(null);
        if (failure == null) return false;
        FrameSnapshot frame = index.atOrBefore(failure.callId, failure.endSequence);
        // The throw event itself has no line snapshot; show the last captured state of that call.
        return frame != null && frame.snapshotId != position && jump(frame.snapshotId);
    }

    String differences() { return differenceText().value(); }

    ReDebugBundle.Text differenceText() {
        FrameSnapshot current = observedSnapshot();
        if (current == null) return ReDebugBundle.parts(ReDebugBundle.term("Variables not captured"));
        FrameSnapshot previous = index.atOrBefore(observedCallId, current.snapshotId - 1);
        if (previous == null) return ReDebugBundle.parts(ReDebugBundle.term("No earlier snapshot in this invocation"));
        Map<String, com.google.gson.JsonElement> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
        for (CapturedValue value : previous.variables) before.put(value.name, value.value);
        for (CapturedValue value : current.variables) after.put(value.name, value.value);
        Set<String> names = new LinkedHashSet<>(before.keySet()); names.addAll(after.keySet());
        java.util.List<Object> result = new java.util.ArrayList<>();
        result.add(ReDebugBundle.term("Captured differences #%s → #%s (same invocation; omitted data is unknown)\n", previous.snapshotId, current.snapshotId));
        int changed = 0;
        for (String name : names) {
            if (before.containsKey(name) == after.containsKey(name) && Objects.equals(before.get(name), after.get(name))) continue;
            changed++;
            result.add(name + ": "); result.add(before.containsKey(name) ? compact(before.get(name)) : ReDebugBundle.term("[not captured]"));
            result.add(" → "); result.add(after.containsKey(name) ? compact(after.get(name)) : ReDebugBundle.term("[not captured]")); result.add("\n");
        }
        if (changed == 0) result.add(ReDebugBundle.term("No captured differences"));
        return new ReDebugBundle.Text(result);
    }

    private static String compact(com.google.gson.JsonElement value) {
        String text = value == null ? "null" : value.toString();
        return text.length() > 1000 ? text.substring(0, 1000) + "… [preview truncated]" : text;
    }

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
