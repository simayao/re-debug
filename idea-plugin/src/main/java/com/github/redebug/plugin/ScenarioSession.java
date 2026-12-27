package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import java.util.UUID;

/** Project-local, bounded latest-state channel. No request contents or credentials. */
final class ScenarioSession {
    final RecordingManifestIndex manifests = new RecordingManifestIndex();
    record Binding(java.nio.file.Path directory, String id) {}
    private Binding binding = new Binding(null, UUID.randomUUID().toString());

    synchronized Binding binding() { return binding; }

    synchronized boolean bind(java.nio.file.Path path) {
        var normalized = path.toAbsolutePath().normalize();
        if (normalized.equals(binding.directory())) return false;
        binding = new Binding(normalized, UUID.randomUUID().toString());
        scenario = selected = "";
        revision = sequence = 0;
        return true;
    }

    synchronized boolean received(Binding source, JsonObject snapshot) {
        if (source != binding) return false;
        received(snapshot);
        return true;
    }
    private long sequence;
    private String scenario = "";
    private String selected = "";
    private long revision;

    synchronized void received(JsonObject snapshot) {
        String next = snapshot.get("id").getAsString();
        long version = snapshot.get("revision").getAsLong();
        if (next.equals(scenario) && version <= revision) return;
        String candidate = snapshot.has("selectedRequest") && snapshot.get("selectedRequest").isJsonPrimitive()
            ? snapshot.get("selectedRequest").getAsString() : "";
        selected = candidate.matches(ScenarioGateway.ID) ? candidate : "";
        scenario = next;
        revision = version;
        sequence++;
    }

    synchronized JsonObject latest() {
        JsonObject state = new JsonObject();
        state.addProperty("sessionId", binding.id());
        state.addProperty("sequence", sequence);
        state.addProperty("scenarioId", scenario);
        state.addProperty("revision", revision);
        state.addProperty("selectedRequest", selected);
        return state;
    }
}
