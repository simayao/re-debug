package com.github.redebug.plugin;

import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** File-backed frozen variables. The cache belongs to one recording and holds at most 64 rows / 8 MiB. */
final class SnapshotVariables extends AbstractList<CapturedValue> {
    static final class Cache {
        private final Path path;
        private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>(16, .75f, true);
        private int bytes;
        Cache(Path path) { this.path = path; }
        synchronized List<CapturedValue> load(long offset, int length, int count, byte[] digest) {
            Entry existing = entries.get(offset);
            if (existing != null) return existing.values;
            HistoryIndex.checkCancelled();
            List<CapturedValue> values;
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                ByteBuffer buffer = ByteBuffer.allocate(length);
                channel.position(offset);
                while (buffer.hasRemaining()) {
                    HistoryIndex.checkCancelled();
                    if (channel.read(buffer) < 0) throw new IOException("Snapshot file was truncated");
                }
                byte[] data = buffer.array();
                if (!Arrays.equals(digest, digest(data))) throw new IOException("Snapshot file changed after indexing");
                JsonObject row = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
                values = new ArrayList<>();
                for (JsonElement element : row.getAsJsonArray("variables")) {
                    JsonObject variable = element.getAsJsonObject();
                    values.add(new CapturedValue(variable.has("name") ? variable.get("name").getAsString() : "?", variable.get("value")));
                }
                if (values.size() != count) throw new IOException("Snapshot variable count changed");
                values = List.copyOf(values);
            } catch (IOException | RuntimeException failure) {
                if (failure instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
                values = new ArrayList<>();
                for (int i = 0; i < count; i++) values.add(new CapturedValue("[unavailable variable " + i + "]",
                    new JsonPrimitive("Recorded snapshot cannot be read: " + failure.getMessage())));
                values = List.copyOf(values);
            }
            while (!entries.isEmpty() && (entries.size() >= 64 || bytes + length > 8 * 1024 * 1024)) {
                var iterator = entries.entrySet().iterator(); Entry removed = iterator.next().getValue();
                bytes -= removed.bytes; iterator.remove();
            }
            if (length <= 8 * 1024 * 1024) { entries.put(offset, new Entry(values, length)); bytes += length; }
            return values;
        }
        synchronized int size() { return entries.size(); }
        private record Entry(List<CapturedValue> values, int bytes) {}
    }
    private final Cache cache;
    private final long offset;
    private final int length, count;
    private final byte[] digest;
    SnapshotVariables(Cache cache, long offset, byte[] row, int count) {
        this.cache = cache; this.offset = offset; this.length = row.length; this.count = count; this.digest = digest(row);
    }
    SnapshotVariables(Cache cache, long offset, int length, int count, byte[] digest) {
        this.cache = cache; this.offset = offset; this.length = length; this.count = count; this.digest = digest.clone();
    }
    long offset() { return offset; }
    int encodedLength() { return length; }
    byte[] rowDigest() { return digest.clone(); }
    @Override public int size() { return count; }
    @Override public CapturedValue get(int index) {
        Objects.checkIndex(index, count);
        return cache.load(offset, length, count, digest).get(index);
    }
    private static byte[] digest(byte[] value) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(value); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
