package com.github.redebug.plugin;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class HistorySessionTest {
    static CallNode call(long id, long parent, long thread) {
        return new CallNode(id, parent, "a.Service", "load", "()V", "same-name", thread, id);
    }
    static FrameSnapshot frame(long id, long call, int line, Long... stack) {
        return new FrameSnapshot(id, call, line, id * 100, List.of(stack), List.of());
    }
    static HistorySession session() {
        Map<Long, CallNode> calls = new LinkedHashMap<>();
        calls.put(1L, call(1, 0, 10)); calls.put(3L, call(3, 1, 10)); calls.put(7L, call(7, 3, 11));
        calls.get(1L).children.add(3L); calls.get(3L).children.add(7L);
        Map<Long, List<FrameSnapshot>> frames = new LinkedHashMap<>();
        frames.put(1L, List.of(frame(2, 1, 20, 1L), frame(15, 1, 22, 1L)));
        // Same source line, different recursive invocation and loop iterations.
        frames.put(3L, List.of(frame(4, 3, 20, 1L, 3L), frame(6, 3, 20, 1L, 3L)));
        frames.put(7L, List.of(frame(8, 7, 30, 3L, 7L)));
        return new HistorySession(new HistoryIndex(new RequestTrace(null, 2, calls, frames)));
    }
    @Test public void jumpsWithoutExecutionAndKeepsParentObservationSeparate() {
        HistorySession s = session();
        assertTrue(s.jump(8)); assertTrue(s.observe(1));
        assertEquals(8, s.cursor().snapshotId);
        assertEquals(2, s.observedSnapshot().snapshotId); // never the later #15
        assertFalse(s.observe(99)); assertEquals(1, s.observedCallId());
        assertFalse(s.jump(9)); assertEquals(8, s.cursor().snapshotId);
        s.move(1); assertEquals(15, s.cursor().snapshotId); assertEquals(1, s.observedCallId());
        s.back(); assertEquals(8, s.cursor().snapshotId); assertEquals(7, s.observedCallId());
    }
    @Test public void separatesSameNamedThreadsAndRespectsScopeAndFilters() {
        HistorySession s = session(); s.setScope(HistorySession.Scope.THREAD);
        assertEquals(List.of(2L, 4L, 6L, 15L), ids(s.visible()));
        s.last(); s.move(1); assertEquals(15, s.cursor().snapshotId);
        s.first(); s.move(-1); assertEquals(2, s.cursor().snapshotId);
        s.filter("service.load", 20); assertEquals(List.of(2L, 4L, 6L), ids(s.visible()));
        s.jump(8); assertEquals(HistorySession.Scope.REQUEST, s.scope()); assertEquals(5, s.visible().size());
        assertEquals("", s.filterText());
        s.setScope(HistorySession.Scope.CALL); assertEquals(List.of(8L), ids(s.visible()));
        s.jump(4); s.setScope(HistorySession.Scope.CALL); s.move(1); assertEquals(6, s.cursor().snapshotId);
        s.observe(1); assertEquals(2, s.observedSnapshot().snapshotId);
    }
    @Test public void asynchronousAncestorsAreCausalRatherThanPhysicalStack() {
        HistorySession s = session(); s.jump(8);
        List<HistoryIndex.StackLayer> stack = s.index.stack(s.cursor());
        assertEquals(List.of(7L, 3L, 1L), stack.stream().map(layer -> layer.callId).toList());
        assertEquals("executing", stack.get(0).kind);
        assertTrue(stack.get(1).kind.contains("async origin"));
        assertTrue(stack.get(2).kind.contains("async origin"));
    }
    @Test public void unknownThreadDoesNotMergeByNameAndMissingDataRemainsVisible() {
        CallNode call = call(1, 99, 0);
        RequestTrace trace = new RequestTrace(null, 2, Map.of(1L, call),
            Map.of(1L, List.of(frame(2, 1, 10, 99L, 1L))));
        HistorySession s = new HistorySession(new HistoryIndex(trace));
        assertEquals("missing call", s.index.stack(s.cursor()).get(1).kind);
        assertTrue(s.observe(99)); assertNull(s.observedSnapshot());
        s.setScope(HistorySession.Scope.THREAD); assertTrue(s.visible().isEmpty());
        s.move(1); assertEquals(2, s.cursor().snapshotId);
    }
    @Test public void emptyHistoryAndCallsWithoutSnapshotsAreSafe() {
        HistorySession s = new HistorySession(new HistoryIndex(new RequestTrace(null, 1, Map.of(1L, call(1, 0, 1)), Map.of())));
        s.first(); s.last(); s.move(1); s.back();
        assertNull(s.cursor()); assertFalse(s.selectCall(1)); assertEquals(1, s.observedCallId());
        assertNull(s.observedSnapshot());
    }
    @Test public void filteringCopyDoesNotChangeCurrentSession() {
        HistorySession s = session(); HistorySession copy = s.copy(); copy.filter("missing", -1);
        assertTrue(copy.visible().isEmpty()); assertEquals(5, s.visible().size());
    }
    @Test public void historicalStepsSkipChildrenAndNeverStepIntoAsyncOrigins() {
        HistorySession s = session();
        s.jump(2); assertTrue(s.stepOver()); assertEquals(15, s.cursor().snapshotId);
        s.jump(4); assertTrue(s.stepOver()); assertEquals(6, s.cursor().snapshotId);
        assertTrue(s.stepOut()); assertEquals(15, s.cursor().snapshotId);
        s.jump(8); assertFalse(s.stepOut()); assertEquals(8, s.cursor().snapshotId);
        s.index.trace.calls.get(3L).failed = true; s.index.trace.calls.get(3L).endSequence = 9;
        s.first(); assertTrue(s.nextException()); assertEquals(6, s.cursor().snapshotId);
        assertFalse(s.nextException()); assertEquals(6, s.cursor().snapshotId);
    }
    @Test public void changeNavigationAndDiffCompareOnlyCapturedValuesWithinOneInvocation() {
        List<FrameSnapshot> frames = new ArrayList<>();
        String[] values = {"{\"count\":1}", "{\"count\":1}", "{\"count\":2}"};
        for (int i = 0; i < 3; i++) frames.add(new FrameSnapshot(i + 2, 1, 20, i, List.of(1L),
            List.of(new CapturedValue("order", com.google.gson.JsonParser.parseString(values[i])))));
        HistorySession s = new HistorySession(new HistoryIndex(new RequestTrace(null, 2,
            Map.of(1L, call(1, 0, 1)), Map.of(1L, frames))));
        assertTrue(s.differences().contains("No earlier"));
        assertFalse(s.nextChange("unknown")); assertEquals(2, s.cursor().snapshotId);
        assertTrue(s.nextChange("order")); assertEquals(4, s.cursor().snapshotId);
        assertTrue(s.differences().contains("#3 → #4"));
        assertTrue(s.differences().contains("order: {\"count\":1} → {\"count\":2}"));
        assertFalse(s.nextChange("order")); s.back(); assertEquals(2, s.cursor().snapshotId);
    }
    private static List<Long> ids(List<FrameSnapshot> frames) { return frames.stream().map(frame -> frame.snapshotId).toList(); }
}
