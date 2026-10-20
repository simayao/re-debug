package com.github.redebug.plugin;

import com.google.gson.*;
import java.util.*;

/** Capture-format interpretation shared by the Swing browser and native XDebugger values. */
final class FrozenValue {
    private FrozenValue() {}
    static boolean reference(JsonElement value) { return value != null && value.isJsonObject() && value.getAsJsonObject().has("ref"); }
    static boolean typed(JsonObject object) { return object.has("type") && object.get("type").isJsonPrimitive(); }
    static List<Map.Entry<String, JsonElement>> children(JsonElement value) {
        if (value == null || value.isJsonNull() || value.isJsonPrimitive() || reference(value)) return List.of();
        if (value.isJsonArray()) {
            JsonArray array = value.getAsJsonArray();
            return new AbstractList<>() {
                @Override public int size() { return array.size(); }
                @Override public Map.Entry<String, JsonElement> get(int index) { return Map.entry("[" + index + "]", array.get(index)); }
            };
        }
        JsonObject object = value.getAsJsonObject();
        List<Map.Entry<String, JsonElement>> children = new ArrayList<>();
        if (typed(object)) {
            if (object.has("fields") && object.get("fields").isJsonObject()) children.addAll(object.getAsJsonObject("fields").entrySet());
            if (object.has("items")) children.add(Map.entry("items", object.get("items")));
            if (object.has("truncated") && object.get("truncated").isJsonPrimitive()
                && object.get("truncated").getAsBoolean()) children.add(Map.entry("[capture truncated]", new JsonPrimitive(true)));
        } else children.addAll(object.entrySet());
        return List.copyOf(children);
    }
}
