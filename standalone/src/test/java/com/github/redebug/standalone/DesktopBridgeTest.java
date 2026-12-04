package com.github.redebug.standalone;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class DesktopBridgeTest {
    @TempDir Path root;
    @Test void readsHistoryAndRejectsTraversalThroughJsonLines() throws Exception {
        Path rec = Files.createDirectory(root.resolve("record-1"));
        Files.writeString(rec.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.write(rec.resolve("calls.jsonl"), List.of("{\"kind\":\"CALL_START\",\"callId\":1,\"className\":\"demo.Service\",\"methodName\":\"run\"}"));
        Files.write(rec.resolve("snapshots.jsonl"), List.of("{\"snapshotId\":4,\"callId\":1,\"line\":12,\"stack\":[1],\"variables\":[{\"name\":\"n\",\"value\":42}]}"));
        Gson gson = new Gson();
        Path unfinished = Files.createDirectory(root.resolve(".unfinished.tmp"));
        Files.writeString(unfinished.resolve("recording.json"), "{\"schemaVersion\":2}");
        String requests = gson.toJson(java.util.Map.of("id", 1, "action", "discover", "params", java.util.Map.of("directory", root.toString()))) + "\n"
            + gson.toJson(java.util.Map.of("id", 2, "action", "history", "params", java.util.Map.of("directory", root.toString(), "recordingId", "record-1"))) + "\n"
            + gson.toJson(java.util.Map.of("id", 3, "action", "snapshot", "params", java.util.Map.of("directory", root.toString(), "recordingId", "record-1", "snapshotId", 4))) + "\n"
            + gson.toJson(java.util.Map.of("id", 4, "action", "history", "params", java.util.Map.of("directory", root.toString(), "recordingId", "../secret"))) + "\n";
        StringWriter response = new StringWriter(); DesktopBridge.serve(new StringReader(requests), response);
        String[] lines = response.toString().split("\n"); assertEquals(4, lines.length);
        assertEquals("record-1", JsonParser.parseString(lines[0]).getAsJsonObject().getAsJsonObject("result").getAsJsonArray("recordings").get(0).getAsString());
        assertEquals(1, JsonParser.parseString(lines[0]).getAsJsonObject().getAsJsonObject("result").getAsJsonArray("recordings").size());
        assertEquals(1, JsonParser.parseString(lines[1]).getAsJsonObject().getAsJsonObject("result").get("total").getAsInt());
        assertEquals("42", JsonParser.parseString(lines[2]).getAsJsonObject().getAsJsonObject("result").getAsJsonArray("variables").get(0).getAsJsonObject().get("json").getAsString());
        assertTrue(JsonParser.parseString(lines[3]).getAsJsonObject().has("error"));
    }
    @Test void slowDownloadDoesNotBlockOtherBridgeRequests() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var started = new java.util.concurrent.CountDownLatch(1); var release = new java.util.concurrent.CountDownLatch(1);
        String instance = "bridge-test-instance";
        server.createContext("/recordings", exchange -> {
            byte[] bytes = ("{\"instanceId\":\"" + instance + "\",\"recordings\":[{\"id\":\"record-1\",\"files\":[{\"name\":\"recording.json\",\"size\":1}]}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("X-ReDebug-Instance", instance); exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.createContext("/recording-file", exchange -> {
            exchange.getResponseHeaders().set("X-ReDebug-Instance", instance);
            exchange.getResponseHeaders().set("X-ReDebug-SHA256", "2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881");
            exchange.getResponseHeaders().set("Content-Range", "bytes 0-0/1"); exchange.sendResponseHeaders(206, 1); started.countDown();
            try { if (release.await(10, java.util.concurrent.TimeUnit.SECONDS)) exchange.getResponseBody().write('x'); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        Path registry = Files.createDirectory(root.resolve(".agents"));
        var props = new java.util.Properties(); props.setProperty("pid", Long.toString(ProcessHandle.current().pid())); props.setProperty("port", Integer.toString(server.getAddress().getPort())); props.setProperty("instance", instance);
        try (var out = Files.newOutputStream(registry.resolve("test.properties"))) { props.store(out, "test"); }
        var requestPipe = new PipedWriter(); var requestInput = new PipedReader(requestPipe);
        var responsePipe = new PipedWriter(); var responses = new BufferedReader(new PipedReader(responsePipe));
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        Thread bridge = new Thread(() -> { try { DesktopBridge.serve(requestInput, responsePipe); } catch (IOException failure) { throw new UncheckedIOException(failure); } }); bridge.start();
        try {
            Gson gson = new Gson();
            requestPipe.write(gson.toJson(java.util.Map.of("id", 1, "action", "remote-download", "params", java.util.Map.of("directory", root.toString(), "instance", instance, "token", "secret", "recordingId", "record-1"))) + "\n"); requestPipe.flush();
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            requestPipe.write(gson.toJson(java.util.Map.of("id", 2, "action", "discover", "params", java.util.Map.of("directory", root.toString()))) + "\n"); requestPipe.flush();
            String first = executor.submit(responses::readLine).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, JsonParser.parseString(first).getAsJsonObject().get("id").getAsInt());
            release.countDown();
            String second = executor.submit(responses::readLine).get(5, java.util.concurrent.TimeUnit.SECONDS);
            var response = JsonParser.parseString(second).getAsJsonObject(); assertEquals(1, response.get("id").getAsInt()); assertTrue(response.has("result"), second);
        } finally {
            release.countDown(); requestPipe.close(); bridge.join(5000); executor.shutdownNow(); server.stop(0); responses.close();
        }
    }

}
