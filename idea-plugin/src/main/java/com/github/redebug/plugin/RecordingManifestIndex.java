package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Project-local. Cache only file stamps and IDs, never request data or full reports. */
final class RecordingManifestIndex {
    private static final int MAX_CACHED = 50_000;
    interface Reader { String read(Path file) throws IOException; }
    private record Entry(BasicFileAttributes stamp, String id) {
        boolean matches(BasicFileAttributes current) {
            return stamp.size() == current.size() && stamp.lastModifiedTime().equals(current.lastModifiedTime())
                && Objects.equals(stamp.fileKey(), current.fileKey());
        }
    }

    private Map<Path, Entry> cache = Map.of();

    synchronized Map<String, Path> unique(Path root, Set<String> wanted, Reader reader) throws IOException {
        if (wanted.isEmpty()) return Map.of();
        var next = new HashMap<Path, Entry>();
        var matches = new HashMap<String, Path>();
        var duplicates = new HashSet<String>();
        // Recheck every manifest stamp: editing an existing file need not touch the root mtime.
        try (var directories = Files.newDirectoryStream(root)) {
            for (Path dir : directories) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Scan cancelled");
                if (dir.getFileName().toString().startsWith(".") || !Files.isDirectory(dir, NOFOLLOW_LINKS)) continue;
                Path file = dir.resolve("recording.json");
                try {
                    var attrs = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile()) continue;
                    Entry entry = cache.get(file);
                    if (entry == null || !entry.matches(attrs)) {
                        var value = JsonParser.parseString(reader.read(file));
                        if (!value.isJsonObject()) continue;
                        var id = value.getAsJsonObject().get("id");
                        if (id == null || !id.isJsonPrimitive() || id.getAsString().isBlank() || id.getAsString().length() > 256) continue;
                        entry = new Entry(attrs, id.getAsString());
                        if (!entry.matches(Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS)))
                            throw new IOException("Recording changed during scan");
                    }
                    if (next.size() < MAX_CACHED) next.put(file, entry);
                    if (wanted.contains(entry.id) && matches.put(entry.id, dir) != null) duplicates.add(entry.id);
                } catch (NoSuchFileException | com.google.gson.JsonParseException incomplete) {
                    // An incomplete manifest cannot establish a link. Retry it on the next refresh.
                }
            }
        }
        cache = next;
        duplicates.forEach(matches::remove);
        return matches;
    }
}
