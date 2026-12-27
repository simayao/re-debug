package com.github.redebug.plugin;

import java.nio.file.Path;
import java.util.List;

record RecordingLink(State state, Path directory) {
    enum State { MATCHED, PENDING, CONFLICT, AMBIGUOUS }

    static RecordingLink resolve(List<RecordingSummary> summaries, String id, String request) {
        RecordingSummary match = null;
        boolean otherRequestMatch = false;
        for (RecordingSummary summary : summaries) {
            boolean sameRequest = !request.isBlank() && request.equals(summary.metadata.getProperty("debug.request.id"));
            if (id.isBlank() ? !sameRequest : !id.equals(summary.metadata.getProperty("recording.id"))) {
                otherRequestMatch |= sameRequest;
                continue;
            }
            if (match != null) return new RecordingLink(State.AMBIGUOUS, null);
            match = summary;
        }
        if (match == null) return new RecordingLink(State.PENDING, null);
        String recorded = match.metadata.getProperty("debug.request.id", "");
        if (!request.isBlank() && (recorded.isBlank() ? otherRequestMatch : !recorded.equals(request)))
            return new RecordingLink(State.CONFLICT, null);
        return new RecordingLink(State.MATCHED, match.directory);
    }
}
