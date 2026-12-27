package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

final class ScenarioIndex {
    private record Entry(BasicFileAttributes stamp, JsonObject summary) {}
    private Map<Path,Entry> cache = Map.of();

    synchronized List<JsonObject> latest(Path directory, int limit) throws IOException {
        var next = new HashMap<Path,Entry>();
        if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            try (var files = Files.newDirectoryStream(directory, "*.json")) {
                for (Path path : files) {
                    try {
                        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attrs.isRegularFile() || attrs.size() > 8 * 1024 * 1024) continue;
                        var old = cache.get(path);
                        if (old != null && old.stamp.size() == attrs.size()
                            && old.stamp.lastModifiedTime().equals(attrs.lastModifiedTime())
                            && Objects.equals(old.stamp.fileKey(), attrs.fileKey())) {
                            next.put(path, old);
                        } else {
                            var snapshot = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                            next.put(path, new Entry(attrs, ScenarioGateway.describe(path, snapshot)));
                        }
                    } catch (IOException | RuntimeException ignored) { /* retry unreadable snapshots on refresh */ }
                }
            }
        }
        cache = next;
        return next.values().stream().map(Entry::summary)
            .sorted(Comparator.comparingLong((JsonObject item) -> item.get("startedAt").getAsLong())
                .reversed().thenComparing(item -> item.get("id").getAsString()))
            .limit(limit).toList();
    }
}
