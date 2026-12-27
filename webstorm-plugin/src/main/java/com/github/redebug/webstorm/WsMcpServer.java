package com.github.redebug.webstorm;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.*;

/** Local, authenticated, stateless Streamable HTTP MCP endpoint (WebStorm edition). */
final class WsMcpServer implements AutoCloseable {
    interface Backend {
        default void close() {}
        JsonArray tools();
        JsonElement call(String name, JsonObject arguments) throws Exception;
    }
    private final HttpServer server;
    private final Backend backend;
    private final ExecutorService executor;
    private final String token = UUID.randomUUID().toString() + UUID.randomUUID();
    WsMcpServer(Backend backend) throws IOException {
        this.backend = backend;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        executor = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), runnable -> {
            Thread thread = new Thread(runnable, "ReDebug-WebStorm-MCP"); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(executor);
        server.createContext("/mcp", exchange -> {
            try {
                String host = exchange.getRequestHeaders().getFirst("Host");
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (!exchange.getRequestURI().getPath().equals("/mcp")) { reply(exchange, 404, ""); return; }
                if (!("127.0.0.1:" + server.getAddress().getPort()).equals(host)
                    || exchange.getRequestHeaders().containsKey("Origin")) { reply(exchange, 403, ""); return; }
                if (auth == null || !MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8), ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
                    reply(exchange, 401, ""); return;
                }
                if (!"POST".equals(exchange.getRequestMethod())) { reply(exchange, 405, ""); return; }
                byte[] bytes = exchange.getRequestBody().readNBytes(65537);
                if (bytes.length > 65536) { reply(exchange, 413, ""); return; }
                JsonObject request;
                try { request = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject(); }
                catch (RuntimeException invalid) { reply(exchange, 200, error(JsonNull.INSTANCE, -32700, "Invalid JSON").toString()); return; }
                JsonElement id = request.has("id") ? request.get("id") : JsonNull.INSTANCE;
                if (!request.has("method") || !request.get("method").isJsonPrimitive()
                    || !"2.0".equals(request.has("jsonrpc") ? request.get("jsonrpc").getAsString() : "")) {
                    reply(exchange, 200, error(id, -32600, "Invalid JSON-RPC request").toString()); return;
                }
                String method = request.get("method").getAsString();
                if (!request.has("id")) { reply(exchange, 202, ""); return; }
                JsonObject params = request.has("params") ? request.getAsJsonObject("params") : new JsonObject();
                JsonElement result;
                switch (method) {
                    case "initialize": {
                        JsonObject init = new JsonObject();
                        String version = params.has("protocolVersion") ? params.get("protocolVersion").getAsString() : "";
                        init.addProperty("protocolVersion", java.util.Set.of("2024-11-05", "2025-03-26", "2025-06-18").contains(version) ? version : "2025-06-18");
                        JsonObject capabilities = new JsonObject(); capabilities.add("tools", new JsonObject()); init.add("capabilities", capabilities);
                        JsonObject info = new JsonObject(); info.addProperty("name", "redebug-webstorm"); info.addProperty("version", "1.0"); init.add("serverInfo", info);
                        init.addProperty("instructions", "Use ws_scripts_list to see this WebStorm project's package.json scripts. "
                            + "ws_script_run starts a script as a WebStorm run configuration, so the process appears in the Run tool window. "
                            + "Poll ws_run_status for progress and use ws_script_stop to stop it.");
                        result = init; break;
                    }
                    case "ping": result = new JsonObject(); break;
                    case "tools/list": { JsonObject list = new JsonObject(); list.add("tools", backend.tools()); result = list; break; }
                    case "tools/call": {
                        JsonObject output = new JsonObject(); JsonArray content = new JsonArray(); JsonObject item = new JsonObject(); item.addProperty("type", "text");
                        try { item.addProperty("text", backend.call(params.get("name").getAsString(), params.has("arguments") ? params.getAsJsonObject("arguments") : new JsonObject()).toString()); }
                        catch (Exception failure) { output.addProperty("isError", true); item.addProperty("text", failureMessage(failure)); }
                        content.add(item); output.add("content", content); result = output; break;
                    }
                    default: reply(exchange, 200, error(id, -32601, "Unknown method").toString()); return;
                }
                JsonObject response = new JsonObject(); response.addProperty("jsonrpc", "2.0"); response.add("id", id); response.add("result", result);
                reply(exchange, 200, response.toString());
            } catch (RuntimeException invalid) {
                reply(exchange, 400, "Invalid request");
            } finally { exchange.close(); }
        });
        server.start();
    }
    private static String failureMessage(Exception failure) {
        Throwable cause = failure;
        while ((cause instanceof ExecutionException || cause instanceof CompletionException) && cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
    String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp"; }
    String token() { return token; }
    String configuration() { return "[mcp_servers.redebug_webstorm]\nurl = \"" + url() + "\"\nhttp_headers = { Authorization = \"Bearer " + token + "\" }\n"; }
    String claudeConfiguration() {
        JsonObject headers = new JsonObject();
        headers.addProperty("Authorization", "Bearer " + token);
        JsonObject connection = new JsonObject();
        connection.addProperty("type", "http");
        connection.addProperty("url", url());
        connection.add("headers", headers);
        JsonObject servers = new JsonObject();
        servers.add("redebug_webstorm", connection);
        JsonObject config = new JsonObject();
        config.add("mcpServers", servers);
        return config.toString();
    }

    private static JsonObject error(JsonElement id, int code, String message) {
        JsonObject response = new JsonObject(); response.addProperty("jsonrpc", "2.0"); response.add("id", id);
        JsonObject error = new JsonObject(); error.addProperty("code", code); error.addProperty("message", message); response.add("error", error); return response;
    }
    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) exchange.getResponseBody().write(bytes);
    }
    @Override public void close() { backend.close(); server.stop(0); executor.shutdownNow(); }
}
