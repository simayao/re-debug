package com.github.redebug.webstorm;

import com.github.redebug.plugin.BrowserSourceMap;
import com.github.redebug.plugin.FrontendSources;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

record ScenarioSource(Path file, int line, int column) {
    @Override public String toString() { return file + ":" + (line + 1) + ":" + (column + 1); }

    static List<ScenarioSource> find(Path root, JsonObject event) throws IOException {
        var maps = new BrowserSourceMap();
        var result = new LinkedHashSet<ScenarioSource>();
        for (String field : List.of("stack", "components")) {
            if (!event.has(field) || !event.get(field).isJsonArray()) continue;
            for (var element : event.getAsJsonArray(field)) {
                if (!element.isJsonObject()) continue;
                var frame = element.getAsJsonObject();
                if (!frame.has("url") || !frame.get("url").isJsonPrimitive()) continue;
                String url = frame.get("url").getAsString();
                if (url.contains("/node_modules/") || url.contains("/@vite/")) continue;
                int line = coordinate(frame, "line"), column = coordinate(frame, "column");
                var mapped = maps.resolve(root, url, line, column);
                if (mapped.isPresent()) {
                    var loc = mapped.get();
                    result.add(new ScenarioSource(loc.file(), Math.toIntExact(loc.line()), Math.toIntExact(loc.column())));
                } else {
                    for (Path file : FrontendSources.resolve(root, url))
                        result.add(new ScenarioSource(file, Math.max(0, line), Math.max(0, column)));
                }
            }
        }
        return List.copyOf(result);
    }

    private static int coordinate(JsonObject frame, String key) {
        if (!frame.has(key) || !frame.get(key).isJsonPrimitive()) return -1;
        try { return Integer.parseInt(frame.get(key).getAsString()); }
        catch (NumberFormatException invalid) { return -1; }
    }
}
