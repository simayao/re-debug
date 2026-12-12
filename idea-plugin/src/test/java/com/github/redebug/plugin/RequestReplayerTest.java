package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.Proxy;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public final class RequestReplayerTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void sendsRecordedBodyAndHeadersDirectlyToLocalTarget() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> received = new AtomicReference<>();
        server.createContext("/prefix/filelist", exchange -> {
            received.set(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                + " " + exchange.getRequestHeaders().getFirst("Content-Type")
                + " " + exchange.getRequestHeaders().getFirst("Authorization")
                + " " + exchange.getRequestHeaders().getFirst("X-Connection-Only"));
            byte[] response = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        ProxySelector previous = ProxySelector.getDefault();
        try {
            ProxySelector.setDefault(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) { throw new AssertionError("Local replay used system proxy"); }
                @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException error) {}
            });
            String result = RequestReplayer.replay(recording(false), "http://127.0.0.1:" + server.getAddress().getPort() + "/prefix");
            assertEquals("HTTP 200\n\nok", result);
            assertEquals("POST /prefix/filelist?q=a%2Fb {\"path\":\"/tmp/demo\"} application/json null null", received.get());
        } finally {
            ProxySelector.setDefault(previous);
            server.stop(0);
        }
    }

    @Test public void interruptingReplayStopsWaitingBeforeServerResponds() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/filelist", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                reached.countDown();
                if (release.await(10, TimeUnit.SECONDS)) exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        RecordingSummary recording = recording(false);
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                RequestReplayer.replay(recording, "http://127.0.0.1:" + server.getAddress().getPort());
            } catch (Exception failure) {
                outcome.set(failure);
            }
        });
        server.start();
        try {
            worker.start();
            assertTrue("Replay did not reach the server", reached.await(5, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(5000);
            assertFalse("Replay kept waiting for the server response", worker.isAlive());
            assertTrue(String.valueOf(outcome.get()), outcome.get() instanceof InterruptedException);
        } finally {
            release.countDown();
            server.stop(0);
            worker.join(5000);
        }
    }

    @Test public void limitsLargeResponses() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] response = new byte[200000];
            java.util.Arrays.fill(response, (byte) 'x');
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            String result = RequestReplayer.replay(recording(false), "http://127.0.0.1:" + server.getAddress().getPort());
            assertTrue(result.endsWith("[response truncated]"));
            assertTrue(result.length() < 66000);
        } finally { server.stop(0); }
    }

    @Test public void refusesTruncatedBodiesBeforeSending() throws Exception {
        try {
            RequestReplayer.replay(recording(true), "http://127.0.0.1:1");
            fail("Expected incomplete request to be rejected");
        } catch (java.io.IOException error) { assertTrue(error.getMessage().contains("truncated")); }
    }

    @Test public void refusesTruncatedRequestMetadataBeforeSending() throws Exception {
        RecordingSummary recording = recording(false);
        recording.metadata.setProperty("request.metadata.truncated", "true");
        try {
            RequestReplayer.replay(recording, "http://127.0.0.1:1");
            fail("Expected incomplete request to be rejected");
        } catch (java.io.IOException error) { assertTrue(error.getMessage().contains("truncated")); }
    }

    @Test public void preservesEncodedPathsAndRejectsInvalidBaseUrls() {
        assertEquals("https://example.org/api/a%2Fb?q=a%2Bb", RequestReplayer.targetUri(
            "http://old/a%2Fb?q=a%2Bb", "https://example.org/api/").toString());
        for (String invalid : List.of("localhost:8080", "file:///tmp", "http://host:99999", "http://host/?q=x", "http://host/#x")) {
            try { RequestReplayer.validateBaseUrl(invalid); fail(invalid); }
            catch (IllegalArgumentException expected) { }
        }
    }
    @Test public void refusesRedactedQueryOrBodyBeforeSending() throws Exception {
        RecordingSummary recording = recording(false); recording.metadata.setProperty("request.redacted", "true");
        java.io.IOException error = assertThrows(java.io.IOException.class,
            () -> RequestReplayer.replay(recording, "http://127.0.0.1:1"));
        assertTrue(error.getMessage().contains("redacted"));
    }

    private RecordingSummary recording(boolean truncated) throws Exception {
        Path path = temporary.newFolder().toPath();
        Properties metadata = new Properties();
        metadata.setProperty("request.method", "POST");
        metadata.setProperty("request.url", "http://original.invalid/filelist?q=a%2Fb");
        metadata.setProperty("request.body.truncated", Boolean.toString(truncated));
        try (var output = Files.newOutputStream(path.resolve("metadata.properties"))) { metadata.store(output, ""); }
        Files.writeString(path.resolve("request-body.bin"), "{\"path\":\"/tmp/demo\"}");
        Properties headers = new Properties();
        headers.setProperty("header.count", "7");
        String[][] values = {{"Content-Type", "application/json"}, {"Authorization", "<redacted>"}, {"Host", "original.invalid"},
            {"Upgrade", "websocket"}, {"HTTP2-Settings", "recorded-settings"},
            {"Connection", "Upgrade, X-Connection-Only"}, {"X-Connection-Only", "stale"}};
        for (int i = 0; i < values.length; i++) {
            headers.setProperty("header." + i + ".name64", encode(values[i][0]));
            headers.setProperty("header." + i + ".value64", encode(values[i][1]));
        }
        try (var output = Files.newOutputStream(path.resolve("request-headers.properties"))) { headers.store(output, ""); }
        return RecordingSummary.load(path);
    }
    private String encode(String text) { return Base64.getUrlEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }
}
