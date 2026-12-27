package com.github.redebug.plugin;

import com.google.gson.JsonObject;

final class ScenarioDelta {
    /** Null requests a complete snapshot. An already committed retry is harmless. */
    static JsonObject apply(JsonObject previous, JsonObject update) {
        if (previous == null || !previous.get("id").equals(update.get("id"))) return null;
        long revision = previous.get("revision").getAsLong();
        if (update.get("revision").getAsLong() <= revision) return previous;
        if (update.get("baseRevision").getAsLong() != revision) return null;
        int prefix = update.get("prefix").getAsInt();
        var before = previous.getAsJsonArray("events");
        var suffix = update.getAsJsonArray("events");
        if (prefix < 0 || prefix > before.size() || prefix + suffix.size() > 1000) return null;
        var events = new com.google.gson.JsonArray();
        for (int j = 0; j < prefix; j++) events.add(before.get(j));
        events.addAll(suffix);
        var merged = update.deepCopy();
        merged.remove("baseRevision");
        merged.remove("prefix");
        merged.add("events", events);
        return merged;
    }
}
