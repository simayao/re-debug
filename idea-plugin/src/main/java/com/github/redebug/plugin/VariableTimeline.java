package com.github.redebug.plugin;

import com.google.gson.JsonElement;
import java.util.*;

/** Changes in one invocation's captured variable; absent and unreadable states are distinct. */
final class VariableTimeline {
    enum Kind { CAPTURED, NOT_CAPTURED, UNAVAILABLE }
    record Value(Kind kind, JsonElement captured) {}
    record Change(long snapshotId, int line, long offsetNanos, Value value) {
        @Override public String toString() {
            String display = switch (value.kind) {
                case NOT_CAPTURED -> ReDebugBundle.message("[not captured]");
                case UNAVAILABLE -> ReDebugBundle.message("Snapshot metadata unavailable");
                case CAPTURED -> String.valueOf(value.captured);
            };
            if (display.length() > 1024) display = display.substring(0, 1024) + "…";
            return "#" + snapshotId + " · +" + String.format(Locale.ROOT, "%.3f", offsetNanos / 1_000_000d)
                + " ms · " + ReDebugBundle.message("line %s", line) + " · " + display;
        }
    }
    record Page(List<Change> changes, int nextRow, Value previous, boolean hasMore, int scanned) {}
    private VariableTimeline() {}

    static Page read(List<FrameSnapshot> frames, String variable, int start, Value previous, int changeLimit, int scanLimit) {
        if (variable.isBlank() || start < 0 || start > frames.size() || changeLimit < 1 || scanLimit < 1)
            throw new IllegalArgumentException("Invalid variable timeline range");
        List<Change> changes = new ArrayList<>();
        int row = start, scanned = 0;
        while (row < frames.size() && changes.size() < changeLimit && scanned < scanLimit) {
            HistoryIndex.checkCancelled();
            FrameSnapshot frame = frames.get(row++); scanned++;
            Value value = value(frame, variable);
            if (!Objects.equals(previous, value)) changes.add(new Change(frame.snapshotId, frame.line, frame.offsetNanos, value));
            previous = value;
        }
        return new Page(List.copyOf(changes), row, previous, row < frames.size(), scanned);
    }

    private static Value value(FrameSnapshot frame, String variable) {
        if (!frame.metadataAvailable) return new Value(Kind.UNAVAILABLE, null);
        boolean unavailable = false;
        for (CapturedValue value : frame.variables) {
            if (value.name.startsWith("[unavailable variable ")) unavailable = true;
            if (variable.equals(value.name)) return new Value(Kind.CAPTURED, value.value);
        }
        return new Value(unavailable ? Kind.UNAVAILABLE : Kind.NOT_CAPTURED, null);
    }
}
