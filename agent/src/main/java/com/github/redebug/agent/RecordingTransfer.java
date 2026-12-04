package com.github.redebug.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.channels.SeekableByteChannel;
import java.nio.ByteBuffer;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Authenticated, bounded access to completed recording files only. */
final class RecordingTransfer implements HttpHandler {
    private static final Set<String> FILES = new HashSet<String>(Arrays.asList("recording.json", "calls.jsonl", "snapshots.jsonl", "interactions.jsonl", "metadata.properties", "request-headers.properties", "request-body.bin", "trace.jsonl", "source-files.properties", "failure.txt"));
    private static final long MAX_FILE = 256L * 1024 * 1024;
    private static final Map<Path, HashEntry> HASHES = new LinkedHashMap<Path, HashEntry>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Path, HashEntry> entry) { return size() > 128; }
    };
    private static final class HashEntry {
        final BasicFileAttributes attributes; final String hash;
        HashEntry(BasicFileAttributes attributes, String hash) { this.attributes = attributes; this.hash = hash; }
    }
    private final AgentConfig config;
    private final boolean file;
    private final java.util.concurrent.Semaphore transferSlot = new java.util.concurrent.Semaphore(1);
    RecordingTransfer(AgentConfig config, boolean file) { this.config = config; this.file = file; }

    @Override public void handle(HttpExchange exchange) throws IOException {
        try {
            if (!config.token.equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Token"))) { respond(exchange, 403, "forbidden"); return; }
            if (!config.instanceId.equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Instance"))) { respond(exchange, 409, "agent_instance_changed"); return; }
            if (!"GET".equals(exchange.getRequestMethod())) { respond(exchange, 405, "method_not_allowed"); return; }
            exchange.getResponseHeaders().set("X-ReDebug-Instance", config.instanceId);
            if (!file) listing(exchange);
            else if (!transferSlot.tryAcquire()) respond(exchange, 429, "transfer_busy");
            else try { transfer(exchange); } finally { transferSlot.release(); }
        } catch (IllegalArgumentException invalid) { respond(exchange, 400, "invalid_request"); }
        catch (IOException unavailable) { if (exchange.getResponseCode() == -1) respond(exchange, 404, "recording_unavailable"); }
        finally { exchange.close(); }
    }
    private void listing(HttpExchange exchange) throws IOException {
        JsonArray records = new JsonArray();
        if (Files.isDirectory(config.outputDirectory, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(config.outputDirectory)) {
                for (Path dir : entries) {
                    if (records.size() >= 1000) break;
                    String id = dir.getFileName().toString();
                    if (!validId(id) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(dir.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)) continue;
                    JsonObject record = new JsonObject(); record.addProperty("id", id); JsonArray files = new JsonArray();
                    for (String name : FILES) {
                        Path path = dir.resolve(name);
                        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                            long size = Files.size(path);
                            JsonObject entry = new JsonObject(); entry.addProperty("name", name); entry.addProperty("size", size); files.add(entry);
                        }
                    }
                    record.add("files", files); records.add(record);
                }
            }
        }
        JsonObject result = new JsonObject(); result.addProperty("instanceId", config.instanceId); result.add("recordings", records);
        byte[] bytes = result.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
    }
    private void transfer(HttpExchange exchange) throws IOException {
        String id = null, name = null;
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null) throw new IllegalArgumentException();
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2); if (parts.length != 2) throw new IllegalArgumentException();
            String value = URLDecoder.decode(parts[1], "UTF-8");
            if (parts[0].equals("id") && id == null) id = value;
            else if (parts[0].equals("file") && name == null) name = value;
            else throw new IllegalArgumentException();
        }
        if (!validId(id) || !FILES.contains(name)) throw new IllegalArgumentException();
        Path dir = config.outputDirectory.resolve(id);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(dir.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing recording");
        Path path = dir.resolve(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing file");
        long size = Files.size(path);
        if (size > MAX_FILE) throw new IOException("File exceeds transfer limit");
        long start = 0, end = size - 1;
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (range != null) {
            if (!range.matches("bytes=[0-9]+-[0-9]+")) { respond(exchange, 416, "invalid_range"); return; }
            String[] bounds = range.substring(6).split("-");
            try { start = Long.parseLong(bounds[0]); end = Long.parseLong(bounds[1]); }
            catch (NumberFormatException invalid) { respond(exchange, 416, "invalid_range"); return; }
            if (start > end || end >= size) { respond(exchange, 416, "invalid_range"); return; }
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + size);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().set("X-ReDebug-SHA256", digest(path));
        long length = size == 0 ? 0 : end - start + 1;
        exchange.sendResponseHeaders(range == null ? 200 : 206, length == 0 ? -1 : length);
        if (length > 0) try (SeekableByteChannel input = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS); OutputStream output = exchange.getResponseBody()) {
            input.position(start); ByteBuffer buffer = ByteBuffer.allocate(32768); long remaining = length;
            while (remaining > 0) {
                buffer.clear(); buffer.limit((int) Math.min(buffer.capacity(), remaining));
                int count = input.read(buffer); if (count < 0) throw new IOException("File changed during transfer");
                output.write(buffer.array(), 0, count); remaining -= count;
            }
        }
    }
    private static String digest(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        synchronized (HASHES) {
            HashEntry entry = HASHES.get(path);
            if (entry != null && entry.attributes.size() == attrs.size() && entry.attributes.lastModifiedTime().equals(attrs.lastModifiedTime()) && java.util.Objects.equals(entry.attributes.fileKey(), attrs.fileKey())) return entry.hash;
        }
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[32768]; int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.size() != after.size() || !attrs.lastModifiedTime().equals(after.lastModifiedTime()) || !java.util.Objects.equals(attrs.fileKey(), after.fileKey())) throw new IOException("File changed during hashing");
        StringBuilder hash = new StringBuilder(); for (byte value : digest.digest()) hash.append(String.format("%02x", value & 255));
        synchronized (HASHES) { HASHES.put(path, new HashEntry(after, hash.toString())); }
        return hash.toString();
    }

    private static boolean validId(String id) { return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,159}") && !id.contains(".."); }
    private static void respond(HttpExchange exchange, int code, String error) throws IOException {
        byte[] bytes = ("{\"error\":\"" + error + "\"}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
