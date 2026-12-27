package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class BrowserSourceMap {
    public record Location(Path file, long line, long column) {}
    private record Position(int source, long line, long column) {}

    private static final String BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static final long MAX_MAP_BYTES = 16 * 1024 * 1024;
    private final Map<Path, Optional<JsonObject>> maps = new HashMap<>();

    public Optional<Location> resolve(Path root, String url, long line, long column) {
        if (line < 0 || column < 0) return Optional.empty();
        try {
            String path = FrontendSources.scriptPath(url);
            if (!path.matches("(?is).+\\.(?:m?js|cjs|tsx?)")) return Optional.empty();
            Path relative = Path.of(path.replaceFirst("^/+", ""));
            for (Path segment : relative) {
                if (segment.toString().equals("..")) return Optional.empty();
            }
            for (int start = 0; start < relative.getNameCount() - 1; start++) {
                Path script = root.resolve(relative.subpath(start, relative.getNameCount()));
                Path map = script.resolveSibling(script.getFileName() + ".map");
                if (!Files.isRegularFile(map)) continue;
                map = map.toRealPath();
                if (!map.startsWith(root)) continue;
                JsonObject document = maps.computeIfAbsent(map, BrowserSourceMap::read).orElse(null);
                if (document == null) return Optional.empty();
                Position position = position(document.get("mappings").getAsString(), line, column);
                if (position == null || position.source < 0 || position.source >= document.getAsJsonArray("sources").size()) {
                    return Optional.empty();
                }
                String source = document.getAsJsonArray("sources").get(position.source).getAsString();
                String base = document.has("sourceRoot") ? document.get("sourceRoot").getAsString() : "";
                if (source.contains("://") || base.contains("://")) return Optional.empty();
                Path candidate = map.getParent().resolve(base).resolve(source).normalize();
                Path file = FrontendSources.inside(root, candidate);
                return file == null ? Optional.empty() : Optional.of(new Location(file, position.line, position.column));
            }
        } catch (IOException | RuntimeException invalid) {
            // An unavailable or malformed map leaves the direct component lookup available.
        }
        return Optional.empty();
    }

    private static Optional<JsonObject> read(Path map) {
        try {
            if (Files.size(map) > MAX_MAP_BYTES) return Optional.empty();
            JsonObject document = JsonParser.parseString(Files.readString(map)).getAsJsonObject();
            if (document.get("version").getAsInt() == 3 && document.has("mappings") && document.has("sources")) {
                return Optional.of(document);
            }
        } catch (IOException | RuntimeException invalid) {
            // A local map can be replaced while the development server rebuilds.
        }
        return Optional.empty();
    }

    private static Position position(String mappings, long targetLine, long targetColumn) {
        long line = 0, generatedColumn = 0, sourceLine = 0, sourceColumn = 0;
        int source = 0;
        Position match = null;
        int[] fields = new int[5];
        for (int offset = 0; offset < mappings.length();) {
            char separator = mappings.charAt(offset);
            if (separator == ';') {
                if (line == targetLine) return match;
                line++;
                generatedColumn = 0;
                offset++;
                continue;
            }
            if (separator == ',') {
                offset++;
                continue;
            }
            int count = 0;
            while (offset < mappings.length() && mappings.charAt(offset) != ';' && mappings.charAt(offset) != ',') {
                long encoded = 0;
                int shift = 0;
                int digit;
                do {
                    if (offset >= mappings.length() || shift > 30) throw new IllegalArgumentException("Invalid source map VLQ");
                    digit = BASE64.indexOf(mappings.charAt(offset++));
                    if (digit < 0) throw new IllegalArgumentException("Invalid source map VLQ");
                    encoded |= (long) (digit & 31) << shift;
                    shift += 5;
                } while ((digit & 32) != 0);
                int magnitude = Math.toIntExact(encoded >>> 1);
                fields[count++] = (encoded & 1) == 0 ? magnitude : -magnitude;
            }
            generatedColumn += fields[0];
            if (line == targetLine && generatedColumn > targetColumn) return match;
            if (count == 1) {
                match = null;
            } else {
                if (count < 4) throw new IllegalArgumentException("Invalid source map segment");
                source = Math.addExact(source, fields[1]);
                sourceLine += fields[2];
                sourceColumn += fields[3];
                if (line == targetLine) match = new Position(source, sourceLine, sourceColumn);
            }
        }
        return line == targetLine ? match : null;
    }
}
