package com.github.redebug.plugin;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;

final class ScenarioQueries {
    private final ScenarioIndex index = new ScenarioIndex();
    private final RecordingSummaryCache recordings = new RecordingSummaryCache();

    JsonElement query(Path root, String name, JsonObject args) throws IOException {
        Path directory = root.resolve(".browser-scenarios");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("No browser scenarios");
        if (name.equals("redebug_scenario_list")) {
            JsonArray rows = new JsonArray();
            for (var row : index.latest(directory, 50)) {
                var summary = row.deepCopy();
                summary.remove("pages");
                rows.add(summary);
            }
            return rows;
        }
        String id = args.get("scenario").getAsString();
        if (!id.matches(ScenarioGateway.ID)) throw new IllegalArgumentException("Invalid scenario ID");
        Path file = directory.resolve(id + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 8388608)
            throw new IOException("Scenario unavailable");
        var snapshot = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        if (!id.equals(snapshot.get("id").getAsString())) throw new IOException("Scenario ID mismatch");
        var events = snapshot.getAsJsonArray("events");
        int offset = args.has("offset") ? args.get("offset").getAsInt() : 0;
        if (offset < 0 || offset > events.size()) throw new IllegalArgumentException("Invalid event offset");
        var summaries = recordings.load(root);
        var output = new JsonObject();
        var rows = new JsonArray();
        int end = Math.min(events.size(), offset + 50);
        for (int j = offset; j < end; j++) {
            var event = events.get(j).getAsJsonObject();
            if (!"request".equals(string(event, "type"))) continue;
            var row = new JsonObject();
            row.addProperty("eventIndex", j);
            for (String field : List.of("networkEventId", "pageId", "candidateCallId")) {
                String value = string(event, field);
                if (value.matches(ScenarioGateway.ID)) row.addProperty(field, value);
            }
            for (String field : List.of("status", "duration", "at")) {
                if (event.has(field) && event.get(field).isJsonPrimitive() && event.getAsJsonPrimitive(field).isNumber())
                    row.addProperty(field, event.get(field).getAsLong());
            }
            row.addProperty("stackDepth", event.has("stack") && event.get("stack").isJsonArray()
                ? event.getAsJsonArray("stack").size() : 0);
            String recording = string(event,"recordingId"), request = string(event,"debugRequestId");
            if (recording.isEmpty() && request.isEmpty()) row.addProperty("link", "UNLINKED");
            else {
                RecordingLink link = RecordingLink.resolve(summaries, recording, request);
                row.addProperty("link", link.state().name());
                if (link.directory() != null) row.addProperty("recording", link.directory().getFileName().toString());
            }
            rows.add(row);
        }
        output.add("requests", rows);
        if (end < events.size()) output.addProperty("nextOffset", end);
        return output;
    }

    private static String string(JsonObject event, String key) {
        return event.has(key) && event.get(key).isJsonPrimitive() ? event.get(key).getAsString() : "";
    }
}
