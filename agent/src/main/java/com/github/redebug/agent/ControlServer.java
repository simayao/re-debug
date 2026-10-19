package com.github.redebug.agent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

final class ControlServer {
    private ControlServer() {}

    static void start(AgentConfig config) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.controlPort), 0);
            server.createContext("/status", new Handler(config, "status"));
            server.createContext("/arm", new Handler(config, "arm"));
            server.createContext("/disarm", new Handler(config, "disarm"));
            server.setExecutor(Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "redebug-control");
                thread.setDaemon(true);
                return thread;
            }));
            server.start();
        } catch (IOException exception) {
            System.err.println("[ReDebug] Control server did not start: " + exception);
        }
    }

    private static final class Handler implements HttpHandler {
        private final AgentConfig config;
        private final String action;

        private Handler(AgentConfig config, String action) {
            this.config = config;
            this.action = action;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!config.token.equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Token"))) {
                respond(exchange, 403, "{\"error\":\"forbidden\"}");
                return;
            }
            if (!"status".equals(action) && !"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }

            if ("arm".equals(action)) {
                if (!Recorder.armNext()) {
                    respond(exchange, 409, statusJson());
                    return;
                }
            } else if ("disarm".equals(action)) {
                Recorder.disarm();
            }
            respond(exchange, 200, statusJson());
        }

        private static String statusJson() {
            return "{\"state\":\"" + Recorder.status() + "\",\"lastRecording\":\""
                + escape(Recorder.lastRecording()) + "\",\"pendingAsync\":" + Recorder.pendingAsync()
                + ",\"lastError\":\"" + escape(Recorder.lastError()) + "\"}";
        }

        private static String escape(String value) {
            StringBuilder escaped = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                char character = value.charAt(i);
                if (character == '\\') escaped.append("\\\\");
                else if (character == '"') escaped.append("\\\"");
                else if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character));
                else escaped.append(character);
            }
            return escaped.toString();
        }

        private static void respond(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }
}
