package com.github.redebug.plugin;

import com.google.gson.JsonPrimitive;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class VariableTimelineTest {
    private static FrameSnapshot frame(long id, Integer value) {
        return new FrameSnapshot(id, 1, 20, id * 100, List.of(1L),
            value == null ? List.of() : List.of(new CapturedValue("count", new JsonPrimitive(value))));
    }

    @Test public void largeValuesHaveBoundedPreviewsAndKeepTheirOriginalContent() {
        var json = new JsonPrimitive("a".repeat(100_000));
        var value = new VariableTimeline.Value(VariableTimeline.Kind.CAPTURED, json);
        var change = new VariableTimeline.Change(2, 20, 0, value);
        assertTrue(change.toString().endsWith("\"" + "a".repeat(1023) + "…"));
        assertSame(change.toString(), change.toString());
        assertSame(json, change.value().captured());
    }

    @Test public void showsOnlyCapturedChangesAndPreservesMissingAndReappearingStates() {
        var page = VariableTimeline.read(List.of(frame(2, 1), frame(3, 1), frame(4, 2), frame(5, null), frame(6, null), frame(7, 2)),
            "count", 0, null, 500, 10000);
        assertEquals(List.of(2L, 4L, 5L, 7L), page.changes().stream().map(VariableTimeline.Change::snapshotId).toList());
        assertEquals(VariableTimeline.Kind.NOT_CAPTURED, page.changes().get(2).value().kind());
        assertEquals(VariableTimeline.Kind.CAPTURED, page.changes().get(3).value().kind());
        assertFalse(page.hasMore()); assertEquals(6, page.scanned());
    }

    @Test public void paginationRetainsBaselineWithoutDuplicatingUnchangedPageBoundary() {
        List<FrameSnapshot> frames = List.of(frame(2, 1), frame(3, 1), frame(4, 2), frame(5, 2), frame(6, 3));
        var first = VariableTimeline.read(frames, "count", 0, null, 1, 10);
        var second = VariableTimeline.read(frames, "count", first.nextRow(), first.previous(), 1, 10);
        var third = VariableTimeline.read(frames, "count", second.nextRow(), second.previous(), 1, 10);
        assertEquals(2, first.changes().get(0).snapshotId());
        assertEquals(4, second.changes().get(0).snapshotId());
        assertEquals(6, third.changes().get(0).snapshotId()); assertFalse(third.hasMore());
    }

    @Test public void unchangedLargeRangeStillRespectsScanBudgetAndCancellation() {
        List<FrameSnapshot> frames = new ArrayList<>();
        for (int i = 0; i < 1000; i++) frames.add(frame(i + 2, 1));
        var first = VariableTimeline.read(frames, "count", 0, null, 100, 20);
        assertEquals(20, first.nextRow()); assertEquals(1, first.changes().size()); assertTrue(first.hasMore());
        var second = VariableTimeline.read(frames, "count", first.nextRow(), first.previous(), 100, 20);
        assertTrue(second.changes().isEmpty()); assertEquals(40, second.nextRow());
        Thread.currentThread().interrupt();
        try { assertThrows(java.util.concurrent.CancellationException.class, () -> VariableTimeline.read(frames, "count", 0, null, 100, 20)); }
        finally { Thread.interrupted(); }
    }

    @Test public void unavailableSnapshotIsNotReportedAsMissingVariable() {
        FrameSnapshot unavailable = new FrameSnapshot(3, 1, -1, 0, List.of(), List.of(), null, false);
        var page = VariableTimeline.read(List.of(frame(2, 1), unavailable, frame(4, 1)), "count", 0, null, 100, 100);
        assertEquals(3, page.changes().size()); assertEquals(VariableTimeline.Kind.UNAVAILABLE, page.changes().get(1).value().kind());
    }
}
