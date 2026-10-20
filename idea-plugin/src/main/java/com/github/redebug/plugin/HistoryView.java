package com.github.redebug.plugin;

import java.util.List;

/** A published position never consults the mutable cursor when the IDE asks for children later. */
record HistoryView(long version, FrameSnapshot cursor, long observedCallId, List<Layer> layers, List<String> diagnostics) {
    record Layer(HistoryIndex.StackLayer identity, FrameSnapshot captured) {
        String provenance(FrameSnapshot cursor) {
            return captured == null ? "Variables not captured"
                : (captured.snapshotId == cursor.snapshotId ? "Captured state" : "Latest previously captured state")
                + " · snapshot #" + captured.snapshotId + " · +" + captured.offsetNanos + " ns"
                + " · age " + Math.max(0, cursor.offsetNanos - captured.offsetNanos) + " ns";
        }
    }

    static HistoryView capture(HistorySession session, long version) {
        FrameSnapshot cursor = session.cursor();
        List<Layer> layers = session.index.stack(cursor).stream()
            .map(layer -> new Layer(layer, session.index.atOrBefore(layer.callId, cursor.snapshotId))).toList();
        return new HistoryView(version, cursor, session.observedCallId(), layers, session.index.trace.diagnostics);
    }
}
