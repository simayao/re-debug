package com.github.redebug.plugin;

import com.google.gson.JsonArray;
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
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;

/**
 * Local HTTP gateway that exposes browser scenario snapshots and a backend
 * navigation command to the WebStorm plugin. Loopback only, bearer token,
 * no CORS: the caller is a JetBrains IDE, not a browser.
 */
final class ScenarioGateway implements AutoCloseable {
    private static final int MAX_SCENARIO_BYTES = 8 * 1024 * 1024;
    private static final int MAX_SCENARIOS = 1000;
    static final String ID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    private final HttpServer server;
    private final ExecutorService executor;
    private final ScenarioSession session;
    private final BiFunction<String, JsonObject, Result> navigator;
    private final String token = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");

    /** @param navigator invoked with the request path and parsed body for POST routes. */
    ScenarioGateway(Path directory, BiFunction<String, JsonObject, Result> navigator) throws IOException {
        this(directory, new ScenarioSession(), navigator);
    }

    ScenarioGateway(Path directory, ScenarioSession session, BiFunction<String, JsonObject, Result> navigator) throws IOException {
        this.session = session;
        session.bind(directory);
        this.navigator = navigator;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "ReDebug-Scenario-Gateway");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    String connection() {
        return server.getAddress().getPort() + ":" + token;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            reply(exchange, route(exchange));
        } catch (RuntimeException invalid) {
            reply(exchange, new Result(400, error(invalid.getMessage() == null ? "Invalid request" : invalid.getMessage())));
        } finally {
            exchange.close();
        }
    }

    private Result route(HttpExchange exchange) throws IOException {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (!("127.0.0.1:" + server.getAddress().getPort()).equals(host)) return new Result(403, error("Loopback only"));
        String authentication = exchange.getRequestHeaders().getFirst("Authorization");
        if (authentication == null || !MessageDigest.isEqual(authentication.getBytes(StandardCharsets.UTF_8),
            ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) return new Result(401, error("Unauthorized"));
        String path = exchange.getRequestURI().getPath();
        if ("/session".equals(path) && "GET".equals(exchange.getRequestMethod()))
            return new Result(200, session.latest());
        if ("/scenarios".equals(path)) {
            if (!"GET".equals(exchange.getRequestMethod())) return new Result(405, error("Use GET"));
            return new Result(200, summary());
        }
        if (path.startsWith("/chain/")) {
            if (!"GET".equals(exchange.getRequestMethod())) return new Result(405,error("Use GET"));
            String id = path.substring("/chain/".length());
            if (!id.matches(ID)) return new Result(400,error("Invalid scenario ID"));
            var binding = session.binding();
            try {
                var report = new ScenarioChain(session.manifests).load(binding.directory(),id);
                if (session.binding()!=binding) return new Result(409,error("Recording directory changed"));
                return new Result(200,report);
            } catch (IOException | RuntimeException invalid) {
                return new Result(422,error("Chain unavailable"));
            }
        }
        if (path.startsWith("/scenario/")) {
            if (!"GET".equals(exchange.getRequestMethod())) return new Result(405, error("Use GET"));
            String id = path.substring("/scenario/".length());
            if (!id.matches(ID)) return new Result(400, error("Invalid scenario ID"));
            return snapshot(session.binding().directory().resolve(id + ".json"));
        }
        if ("/openBackend".equals(path)) {
            if (!"POST".equals(exchange.getRequestMethod())) return new Result(405, error("Use POST"));
            byte[] bytes = exchange.getRequestBody().readNBytes(65537);
            if (bytes.length > 65536) return new Result(413, error("Body exceeds the size limit"));
            JsonObject body;
            try {
                body = bytes.length == 0 ? new JsonObject() : JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException invalidJson) {
                return new Result(400, error("Body must be a JSON object"));
            }
            return navigator.apply(path, body);
        }
        return new Result(404, error("Unknown endpoint"));
    }

    private final ScenarioIndex index = new ScenarioIndex();

    private JsonObject summary() throws IOException {
        JsonArray scenarios = new JsonArray();
        index.latest(session.binding().directory(), MAX_SCENARIOS).forEach(scenarios::add);
        JsonObject result = new JsonObject();
        result.add("scenarios", scenarios);
        return result;
    }

    static JsonObject describe(Path file, JsonObject snapshot) {
        JsonObject item = new JsonObject();
        item.addProperty("id", file.getFileName().toString().replaceFirst("\\.json$", ""));
        item.addProperty("startedAt", snapshot.has("startedAt") && snapshot.get("startedAt").isJsonPrimitive()
            ? snapshot.get("startedAt").getAsLong() : 0);
        item.addProperty("revision", snapshot.has("revision") && snapshot.get("revision").isJsonPrimitive()
            ? snapshot.get("revision").getAsLong() : 0);
        item.addProperty("dropped", snapshot.has("dropped") && snapshot.get("dropped").isJsonPrimitive()
            ? snapshot.get("dropped").getAsLong() : 0);
        JsonArray pages = new JsonArray();
        int requests = 0;
        int frontendCalls = 0;
        int clicks = 0;
        if (snapshot.has("events") && snapshot.get("events").isJsonArray()) {
            for (var element : snapshot.getAsJsonArray("events")) {
                if (!element.isJsonObject()) continue;
                JsonObject event = element.getAsJsonObject();
                String type = event.has("type") && event.get("type").isJsonPrimitive() ? event.get("type").getAsString() : "";
                if ("navigation".equals(type)) pages.add(event.has("url") && event.get("url").isJsonPrimitive()
                    ? event.get("url").getAsString() : "");
                else if ("request".equals(type)) requests++;
                else if ("frontendCall".equals(type)) frontendCalls++;
                else if ("click".equals(type)) clicks++;
            }
        }
        item.add("pages", pages);
        item.addProperty("requests", requests);
        item.addProperty("frontendCalls", frontendCalls);
        item.addProperty("clicks", clicks);
        return item;
    }

    private Result snapshot(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return new Result(404, error("Unknown scenario ID"));
        if (Files.size(file) > MAX_SCENARIO_BYTES) return new Result(413, error("Scenario exceeds the size limit"));
        // Parsed and re-serialized so the response is always valid JSON even for a damaged file.
        try {
            return new Result(200, JsonParser.parseString(Files.readString(file)).getAsJsonObject());
        } catch (IOException | RuntimeException damaged) {
            return new Result(500, error("Scenario snapshot is damaged"));
        }
    }

    private static JsonObject error(String message) {
        JsonObject error = new JsonObject();
        error.addProperty("error", message);
        return error;
    }

    private static void reply(HttpExchange exchange, Result result) throws IOException {
        byte[] bytes = result.body().toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(result.status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** A route result carrying an HTTP status plus the JSON body. */
    record Result(int status, JsonObject body) {}

    @Override public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
