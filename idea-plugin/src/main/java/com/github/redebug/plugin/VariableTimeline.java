package com.github.redebug.plugin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import java.io.IOException;
import java.io.Writer;
import java.util.*;

/** Changes in one invocation's captured variable; absent and unreadable states are distinct. */
final class VariableTimeline {
    enum Kind { CAPTURED, NOT_CAPTURED, UNAVAILABLE }
    record Value(Kind kind, JsonElement captured) {}
    private static final int PREVIEW_LIMIT = 1024;
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    record Change(long snapshotId, int line, long offsetNanos, Value value, String display) {
        Change(long snapshotId, int line, long offsetNanos, Value value) {
            this(snapshotId, line, offsetNanos, value, format(snapshotId, line, offsetNanos, value));
        }

        @Override public String toString() { return display; }
    }

    private static String format(long snapshotId, int line, long offsetNanos, Value value) {
        String display = switch (value.kind) {
            case NOT_CAPTURED -> ReDebugBundle.message("[not captured]");
            case UNAVAILABLE -> ReDebugBundle.message("Snapshot metadata unavailable");
            case CAPTURED -> preview(value.captured);
        };
        return "#" + snapshotId + " · +" + String.format(Locale.ROOT, "%.3f", offsetNanos / 1_000_000d)
            + " ms · " + ReDebugBundle.message("line %s", line) + " · " + display;
    }

    private static String preview(JsonElement value) {
        StringBuilder result = new StringBuilder();
        IOException limitReached = new IOException("Variable preview limit reached");
        Writer output = new Writer() {
            @Override public void write(char[] chars, int offset, int length) throws IOException {
                int count = Math.min(length, PREVIEW_LIMIT - result.length());
                result.append(chars, offset, count);
                if (count < length) throw limitReached;
            }

            @Override public void write(String text, int offset, int length) throws IOException {
                int count = Math.min(length, PREVIEW_LIMIT - result.length());
                result.append(text, offset, offset + count);
                if (count < length) throw limitReached;
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
        try {
            JSON.toJson(value, output);
        } catch (JsonIOException failure) {
            if (failure.getCause() != limitReached) throw failure;
            if (Character.isHighSurrogate(result.charAt(result.length() - 1))) result.setLength(result.length() - 1);
            result.append('…');
        }
        return result.toString();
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
