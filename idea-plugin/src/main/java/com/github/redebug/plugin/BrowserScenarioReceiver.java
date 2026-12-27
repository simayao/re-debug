package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

final class BrowserScenarioReceiver implements AutoCloseable {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final String ID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{64}");
    private final HttpServer server;
    private final String token;
    private final Consumer<Path> listener;
    private String pairedOrigin;
    private final ScenarioSession session;

    BrowserScenarioReceiver(Path directory) throws IOException {
        this(directory, 0, null, null);
    }

    /**
     * @param port     0 binds an ephemeral port; a fixed port lets the extension pairing survive IDEA restarts
     * @param token    previously issued 64-hex token, or {@code null} to generate a fresh one
     * @param listener invoked on the server thread after a scenario snapshot is written
     */
    BrowserScenarioReceiver(Path directory, int port, String token, Consumer<Path> listener) throws IOException {
        this(directory, port, token, listener, new ScenarioSession());
    }

    BrowserScenarioReceiver(Path directory, int port, String token, Consumer<Path> listener, ScenarioSession session) throws IOException {
        this.session = session;
        session.bind(directory);
        this.listener = listener;
        this.token = token != null && TOKEN.matcher(token).matches() ? token
            : (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", Math.max(0, Math.min(port, 65535))), 8);
        server.createContext("/scenario", this::receive);
        server.start();
    }

    String connection() {
        return server.getAddress().getPort() + ":" + token;
    }

    private void receive(HttpExchange exchange) throws IOException {
        try {
            exchange.sendResponseHeaders(handle(exchange), -1);
        } finally {
            exchange.close();
        }
    }

    private int handle(HttpExchange exchange) throws IOException {
        var headers = exchange.getRequestHeaders();
        String origin = headers.getFirst("Origin");
        if (!exchange.getRequestURI().toString().equals("/scenario")
            || !("127.0.0.1:" + server.getAddress().getPort()).equals(headers.getFirst("Host"))
            || origin == null || !origin.matches("chrome-extension://[a-p]{32}")) return 403;
        if (pairedOrigin != null && !pairedOrigin.equals(origin)) return 403;
        var responseHeaders = exchange.getResponseHeaders();
        responseHeaders.set("Access-Control-Allow-Origin", origin);
        responseHeaders.set("Vary", "Origin");
        responseHeaders.set("Access-Control-Expose-Headers", "X-ReDebug-Delta");
        responseHeaders.set("X-ReDebug-Delta", "1");
        if ("OPTIONS".equals(exchange.getRequestMethod())) {
            responseHeaders.set("Access-Control-Allow-Methods", "POST");
            responseHeaders.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
            return 204;
        }
        if (!"POST".equals(exchange.getRequestMethod())) return 405;
        String authentication = headers.getFirst("Authorization");
        if (authentication == null || !MessageDigest.isEqual(authentication.getBytes(StandardCharsets.UTF_8),
            ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) return 401;

        var source = session.binding();
        Path directory = source.directory();
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BYTES + 1);
        return store(directory, bytes, snapshot -> {
            pairedOrigin = origin;
            if (!session.received(source, snapshot)) return;
            if (listener != null) listener.accept(directory.resolve(snapshot.get("id").getAsString() + ".json"));
        });
    }

    static int store(Path directory, byte[] bytes, Consumer<JsonObject> committed) throws IOException {
        if (bytes.length > MAX_BYTES) return 413;
        try {
            JsonObject snapshot = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String id = snapshot.get("id").getAsString();
            long revision = snapshot.get("revision").getAsLong();
            if (!id.matches(ID) || revision < 1 || snapshot.get("version").getAsInt() != 1
                || snapshot.getAsJsonArray("events").size() > 1000) return 400;

            Files.createDirectories(directory);
            Path destination = directory.resolve(id + ".json");
            JsonObject previous = null;
            if (Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.size(destination) > MAX_BYTES) return 413;
                previous = JsonParser.parseString(Files.readString(destination)).getAsJsonObject();
                if (previous.get("revision").getAsLong() >= revision) return 204;
            }
            if (snapshot.has("baseRevision")) {
                snapshot = ScenarioDelta.apply(previous, snapshot);
                if (snapshot == null) return 409;
                bytes = snapshot.toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_BYTES) return 413;
            }
            Path temporary = Files.createTempFile(directory, "scenario-", ".tmp");
            try {
                Files.write(temporary, bytes);
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            committed.accept(snapshot);
            return 204;
        } catch (RuntimeException invalid) {
            return 400;
        }
    }

    @Override public void close() {
        server.stop(0);
    }
}
