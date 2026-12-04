package com.github.redebug.standalone;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;

/** Downloads a completed recording to a temporary directory and publishes only after validation. */
final class RecordingDownloader {
    private static final Set<String> FILES = Set.of("recording.json", "calls.jsonl", "snapshots.jsonl", "interactions.jsonl", "metadata.properties", "request-headers.properties", "request-body.bin", "trace.jsonl", "source-files.properties", "failure.txt");
    private static final java.util.concurrent.ScheduledExecutorService TIMEOUTS = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "redebug-download-timeouts"); thread.setDaemon(true); return thread;
    });
    private static final long MAX_FILE = 256L * 1024 * 1024, MAX_TOTAL = 512L * 1024 * 1024;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).proxy(new ProxySelector() {
        @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
    }).build();
    private final Duration chunkTimeout;
    RecordingDownloader() { this(Duration.ofMinutes(2)); }
    RecordingDownloader(Duration chunkTimeout) { this.chunkTimeout = chunkTimeout; }
    record Item(String id, Map<String, Long> files) { @Override public String toString() { return id; } }
    List<Item> list(LocalTargets.Target target, String token) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(request(target, token, "/recordings"), HttpResponse.BodyHandlers.ofString());
        check(response.statusCode(), response.headers(), target);
        try {
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!target.instance().equals(body.get("instanceId").getAsString())) throw new IOException("Agent instance changed");
            List<Item> items = new ArrayList<>();
            for (JsonElement element : body.getAsJsonArray("recordings")) {
                JsonObject record = element.getAsJsonObject(); String id = record.get("id").getAsString();
                if (!validId(id)) throw new IOException("Invalid recording identifier");
                Map<String, Long> files = new LinkedHashMap<>(); long total = 0;
                for (JsonElement f : record.getAsJsonArray("files")) {
                    JsonObject item = f.getAsJsonObject(); String name = item.get("name").getAsString(); long size = item.get("size").getAsLong();
                    if (!FILES.contains(name) || size < 0 || size > MAX_FILE || files.put(name, size) != null) throw new IOException("Invalid recording file metadata");
                    total += size; if (total > MAX_TOTAL) throw new IOException("Recording exceeds download limit");
                }
                if (!files.containsKey("recording.json")) throw new IOException("Recording manifest missing");
                items.add(new Item(id, Map.copyOf(files)));
            }
            items.sort(Comparator.comparing(Item::id).reversed()); return List.copyOf(items);
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException invalid) { throw new IOException("Invalid recording list", invalid); }
    }
    Path download(LocalTargets.Target target, String token, Item item, Path root) throws IOException, InterruptedException {
        if (!validId(item.id()) || !item.files().containsKey("recording.json")) throw new IOException("Invalid recording metadata");
        long total = 0;
        for (var entry : item.files().entrySet()) {
            if (!FILES.contains(entry.getKey()) || entry.getValue() == null || entry.getValue() < 0 || entry.getValue() > MAX_FILE) throw new IOException("Invalid file metadata");
            total += entry.getValue(); if (total > MAX_TOTAL) throw new IOException("Recording exceeds download limit");
        }
        Files.createDirectories(root);
        // The root lock serializes cache cleanup with all cooperating downloads, including publication.
        Path rootLock = root.resolve(".redebug-downloads.lock");
        try (var channel = java.nio.channels.FileChannel.open(rootLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            java.nio.channels.FileLock lock;
            try { lock = channel.tryLock(); } catch (java.nio.channels.OverlappingFileLockException busy) { throw new IOException("Another download is in progress", busy); }
            if (lock == null) throw new IOException("Another download is in progress");
            try (lock) {
                cleanupExpired(root, java.time.Instant.now().minus(Duration.ofDays(7)));
                return downloadLocked(target, token, item, root);
            }
        }
    }
    private Path downloadLocked(LocalTargets.Target target, String token, Item item, Path root) throws IOException, InterruptedException {
        Path destination = root.resolve(item.id());
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Recording already exists: " + item.id());
        String identity = HexFormat.of().formatHex(sha256().digest((target.instance() + "\n" + item.id()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path temporary = root.resolve(".redebug-download-" + identity);
        try { Files.createDirectory(temporary); } catch (FileAlreadyExistsException exists) {
            if (!Files.isDirectory(temporary, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid download cache", exists);
        }
        Path lockPath = temporary.resolve(".lock");
        try (var channel = java.nio.channels.FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            java.nio.channels.FileLock lock;
            try { lock = channel.tryLock(); } catch (java.nio.channels.OverlappingFileLockException busy) { throw new IOException("Download already in progress", busy); }
            if (lock == null) throw new IOException("Download already in progress");
            try (lock) {
                validateCache(temporary, item.files().keySet());
                for (var entry : item.files().entrySet()) downloadFile(target, token, item.id(), entry.getKey(), entry.getValue(), temporary);
                for (String name : item.files().keySet()) {
                    Path part = temporary.resolve(name + ".part"), complete = temporary.resolve(name);
                    if (Files.exists(part, LinkOption.NOFOLLOW_LINKS)) Files.move(part, complete);
                }
            }
        }
        Files.delete(lockPath);
        return Files.move(temporary, destination);
    }
    private static void validateCache(Path cache, Set<String> expected) throws IOException {
        List<Path> obsolete = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(cache)) {
            for (Path path : entries) {
                String name = path.getFileName().toString();
                if (name.equals(".lock")) continue;
                String base = name.endsWith(".part") ? name.substring(0, name.length() - 5) : name;
                if (!FILES.contains(base) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid download cache entry: " + name);
                if (!expected.contains(base)) obsolete.add(path);
            }
        }
        // Only known files belonging to this generated cache can be removed.
        for (Path path : obsolete) Files.delete(path);
    }
    static void cleanupExpired(Path root, java.time.Instant cutoff) throws IOException {
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root, ".redebug-download-*")) {
            int checked = 0;
            for (Path dir : dirs) {
                if (++checked > 1000) break;
                if (!dir.getFileName().toString().matches("\\.redebug-download-[0-9a-f]{64}") || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                List<Path> children = new ArrayList<>(); boolean eligible = Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff);
                try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        String base = name.endsWith(".part") ? name.substring(0, name.length() - 5) : name;
                        if ((!name.equals(".lock") && !FILES.contains(base)) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            || !Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff)) { eligible = false; break; }
                        children.add(file);
                    }
                }
                if (eligible) {
                    try { for (Path child : children) Files.delete(child); Files.delete(dir); }
                    catch (NoSuchFileException ignored) { /* A cache may disappear between checks. */ }
                }
            }
        }
    }
    private void downloadFile(LocalTargets.Target target, String token, String id, String name, long expected, Path temporary) throws IOException, InterruptedException {
        Path part = temporary.resolve(name + ".part"), complete = temporary.resolve(name);
        if (Files.exists(complete, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.exists(part, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(complete, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid download cache");
            Files.move(complete, part);
        }
        if (Files.exists(part, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(part, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid download cache");
        long offset = Files.exists(part, LinkOption.NOFOLLOW_LINKS) ? Files.size(part) : 0;
        if (offset > expected) throw new IOException("Cached file exceeds expected size: " + name);
        String query = "/recording-file?id=" + URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8) + "&file=" + URLEncoder.encode(name, java.nio.charset.StandardCharsets.UTF_8);
        String hash = null;
        // Even an already complete cache entry is checked against the current remote digest.
        boolean first = true;
        while (first || offset < expected) {
            first = false;
            long start = offset == expected && expected > 0 ? expected - 1 : offset;
            long end = expected == 0 ? -1 : Math.min(expected - 1, start + 4L * 1024 * 1024 - 1);
            HttpRequest.Builder builder = requestBuilder(target, token, query);
            if (expected > 0) builder.header("Range", "bytes=" + start + "-" + end);
            HttpResponse<InputStream> response = client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                var timeout = TIMEOUTS.schedule(() -> { try { input.close(); } catch (IOException ignored) { } }, chunkTimeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
                try {
                int status = expected == 0 ? 200 : 206;
                if (response.statusCode() != status) throw new IOException("Agent transfer HTTP " + response.statusCode());
                if (!target.instance().equals(response.headers().firstValue("X-ReDebug-Instance").orElse(""))) throw new IOException("Agent instance changed");
                String current = response.headers().firstValue("X-ReDebug-SHA256").orElseThrow(() -> new IOException("Missing file digest"));
                if (!current.matches("[0-9a-f]{64}") || hash != null && !hash.equals(current)) throw new IOException("File changed during transfer: " + name);
                hash = current;
                if (expected > 0 && !response.headers().firstValue("Content-Range").orElse("").equals("bytes " + start + "-" + end + "/" + expected)) throw new IOException("Invalid transfer range");
                boolean append = offset < expected;
                try (OutputStream output = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE, append ? StandardOpenOption.APPEND : StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] buffer = new byte[32768]; int count; long received = 0, length = expected == 0 ? 0 : end - start + 1;
                    while ((count = input.read(buffer)) != -1) {
                        received += count; if (received > length) throw new IOException("Invalid chunk size");
                        if (append) { output.write(buffer, 0, count); offset += count; }
                    }
                    if (received != length) throw new IOException("Incomplete chunk");
                }
                } finally { timeout.cancel(false); }
            }
        }
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(part, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[32768]; int count; while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        if (Files.size(part) != expected || !HexFormat.of().formatHex(digest.digest()).equals(hash)) {
            Files.delete(part); throw new IOException("File failed size or digest validation: " + name);
        }
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private HttpRequest.Builder requestBuilder(LocalTargets.Target target, String token, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.port() + path)).timeout(Duration.ofMinutes(2))
            .header("X-ReDebug-Token", token).header("X-ReDebug-Instance", target.instance());
    }
    private HttpRequest request(LocalTargets.Target target, String token, String path) {
        return requestBuilder(target, token, path).GET().build();
    }
    private static void check(int status, HttpHeaders headers, LocalTargets.Target target) throws IOException {
        if (status != 200) throw new IOException("Agent transfer HTTP " + status);
        if (!target.instance().equals(headers.firstValue("X-ReDebug-Instance").orElse(""))) throw new IOException("Agent instance changed");
    }
    private static boolean validId(String id) { return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,159}") && !id.contains(".."); }
}
