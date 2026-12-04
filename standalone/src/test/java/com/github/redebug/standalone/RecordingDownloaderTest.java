package com.github.redebug.standalone;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class RecordingDownloaderTest {
    @TempDir Path root;
    @Test void removesOnlyOldRecognizedCacheDirectories() throws Exception {
        var old = java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(java.time.Duration.ofDays(8)));
        Path expired = Files.createDirectory(root.resolve(".redebug-download-" + "a".repeat(64)));
        Path part = Files.writeString(expired.resolve("calls.jsonl.part"), "partial");
        Files.setLastModifiedTime(part, old); Files.setLastModifiedTime(expired, old);
        Path recent = Files.createDirectory(root.resolve(".redebug-download-" + "b".repeat(64)));
        Files.writeString(recent.resolve("calls.jsonl.part"), "active");
        Path unknown = Files.createDirectory(root.resolve(".redebug-download-" + "c".repeat(64)));
        Path keep = Files.writeString(unknown.resolve("other.txt"), "keep");
        Files.setLastModifiedTime(keep, old); Files.setLastModifiedTime(unknown, old);
        Path outside = Files.writeString(root.resolve("outside"), "keep");
        Path linked = Files.createDirectory(root.resolve(".redebug-download-" + "d".repeat(64)));
        Files.createSymbolicLink(linked.resolve("calls.jsonl.part"), outside); Files.setLastModifiedTime(linked, old);
        RecordingDownloader.cleanupExpired(root, java.time.Instant.now().minus(java.time.Duration.ofDays(7)));
        assertFalse(Files.exists(expired)); assertTrue(Files.exists(recent)); assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(linked)); assertEquals("keep", Files.readString(outside));
    }
    @Test void stalledResponseBodyIsCancelled() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/recording-file", exchange -> {
            exchange.getResponseHeaders().set("X-ReDebug-Instance", "instance");
            exchange.getResponseHeaders().set("X-ReDebug-SHA256", "a".repeat(64));
            exchange.getResponseHeaders().set("Content-Range", "bytes 0-9/10");
            exchange.sendResponseHeaders(206, 10);
            try { release.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.start();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var target = new LocalTargets.Target(1, server.getAddress().getPort(), "instance", "test", "test");
            var item = new RecordingDownloader.Item("record-1", Map.of("recording.json", 10L));
            var future = executor.submit(() -> assertThrows(java.io.IOException.class, () -> new RecordingDownloader(java.time.Duration.ofMillis(150)).download(target, "token", item, root)));
            future.get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(Files.exists(root.resolve("record-1")));
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }
    @Test void resumesAnInterruptedChunkAndValidatesTheWholeFile() throws Exception {
        byte[] data = "a completed recording manifest".getBytes(StandardCharsets.UTF_8);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/recording-file", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            int start = Integer.parseInt(range.substring(6, range.indexOf('-')));
            int end = Integer.parseInt(range.substring(range.indexOf('-') + 1));
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.getResponseHeaders().set("X-ReDebug-Instance", "instance");
            exchange.getResponseHeaders().set("X-ReDebug-SHA256", hash);
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            boolean interrupted = calls.getAndIncrement() == 0;
            exchange.sendResponseHeaders(206, interrupted ? 7 : end - start + 1);
            try (var output = exchange.getResponseBody()) {
                if (interrupted) output.write(data, start, 7);
                else { assertEquals(7, start); output.write(data, start, end - start + 1); }
            } catch (java.io.IOException expectedForInterruptedResponse) { }
        });
        server.start();
        try {
            var target = new LocalTargets.Target(1, server.getAddress().getPort(), "instance", "test", "test");
            var item = new RecordingDownloader.Item("record-1", Map.of("recording.json", (long) data.length));
            var downloader = new RecordingDownloader();
            assertThrows(java.io.IOException.class, () -> downloader.download(target, "token", item, root));
            assertFalse(Files.exists(root.resolve("record-1")));
            Path cache;
            try (var paths = Files.list(root)) { cache = paths.filter(p -> p.getFileName().toString().startsWith(".redebug-download-") && Files.isDirectory(p)).findFirst().orElseThrow(); }
            Files.writeString(cache.resolve("calls.jsonl"), "obsolete");
            Files.writeString(cache.resolve("unknown.txt"), "do not remove");
            assertThrows(java.io.IOException.class, () -> downloader.download(target, "token", item, root));
            assertTrue(Files.exists(cache.resolve("unknown.txt")));
            Files.delete(cache.resolve("unknown.txt"));
            Path result = downloader.download(target, "token", item, root);
            assertFalse(Files.exists(result.resolve("calls.jsonl")));
            assertArrayEquals(data, Files.readAllBytes(result.resolve("recording.json")));
            assertEquals(2, calls.get());
        } finally { server.stop(0); }
    }
}
