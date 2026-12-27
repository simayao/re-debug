package com.github.redebug.plugin;

import java.io.IOException;
import java.net.ConnectException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;

final class AgentControlClient {
    // One client per plugin: HttpClient owns a connection pool and selector thread, and every
    // control request targets loopback, so instances can safely share it.
    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .proxy(new DirectProxySelector())
        .build();
    private final RecorderSettings.Data settings;

    AgentControlClient(RecorderSettings.Data settings) {
        this.settings = snapshot(settings);
    }

    static RecorderSettings.Data snapshot(RecorderSettings.Data settings) {
        RecorderSettings.Data copy = new RecorderSettings.Data();
        copy.controlPort = settings.controlPort; copy.token = settings.token;
        copy.selectedAgentInstance = settings.selectedAgentInstance;
        copy.automaticControlPort = settings.automaticControlPort;
        copy.requestMethod = settings.requestMethod; copy.requestPath = settings.requestPath;
        copy.requestHeader = settings.requestHeader; copy.requestHeaderValue = settings.requestHeaderValue;
        return copy;
    }

    AgentControlClient(RecorderSettings.Data settings, AgentEndpoint endpoint) {
        this(settings);
        this.settings.controlPort = endpoint.port(); this.settings.selectedAgentInstance = endpoint.instance();
    }

    String status() throws IOException, InterruptedException {
        return send("status", "GET");
    }

    String arm() throws IOException, InterruptedException {
        return arm(settings.requestMethod, settings.requestPath, settings.requestHeader, settings.requestHeaderValue);
    }

    String arm(String method, String path, String header, String value) throws IOException, InterruptedException {
        com.google.gson.JsonObject status;
        try { status = com.google.gson.JsonParser.parseString(status()).getAsJsonObject(); }
        catch (RuntimeException invalid) { throw new IOException("Invalid Agent status response", invalid); }
        if (!status.has("protocolVersion") || status.get("protocolVersion").getAsInt() != 1
            || !status.has("capabilities") || !status.getAsJsonArray("capabilities")
                .contains(new com.google.gson.JsonPrimitive("requestFilter")))
            throw new IOException("Agent does not support precise recording. Restart the target application with the updated Agent.");
        prepare(status);
        return send("arm", "POST", method, path, header, value);
    }

    String startContinuous() throws IOException, InterruptedException {
        MarketplaceLicense.requireContinuousRecording();
        com.google.gson.JsonObject status;
        try { status = com.google.gson.JsonParser.parseString(status()).getAsJsonObject(); }
        catch (RuntimeException invalid) { throw new IOException("Invalid Agent status response", invalid); }
        if (!status.has("protocolVersion") || status.get("protocolVersion").getAsInt() != 1
            || !status.has("capabilities") || !status.getAsJsonArray("capabilities")
                .contains(new com.google.gson.JsonPrimitive("continuousRecording")))
            throw new IOException("This Agent does not support continuous recording. Restart the application with the updated Agent.");
        prepare(status);
        return send("start", "POST", settings.requestMethod, settings.requestPath, settings.requestHeader, settings.requestHeaderValue);
    }

    String stopContinuous() throws IOException, InterruptedException {
        // Disarm also stops continuous admission and remains compatible with older Agents.
        return send("disarm", "POST");
    }

    String prepare() throws IOException, InterruptedException {
        com.google.gson.JsonObject status;
        try { status = com.google.gson.JsonParser.parseString(status()).getAsJsonObject(); }
        catch (RuntimeException invalid) { throw new IOException("Invalid Agent status response", invalid); }
        return prepare(status).toString();
    }

    private com.google.gson.JsonObject prepare(com.google.gson.JsonObject status) throws IOException, InterruptedException {
        if (!status.has("capabilities") || !status.getAsJsonArray("capabilities").contains(new com.google.gson.JsonPrimitive("prepareInstrumentation"))) return status;
        if (status.has("preparation") && "ready".equals(status.getAsJsonObject("preparation").get("phase").getAsString())) return status;
        try { status = com.google.gson.JsonParser.parseString(send("prepare", "POST")).getAsJsonObject(); }
        catch (RuntimeException invalid) { throw new IOException("Invalid Agent preparation response", invalid); }
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(2);
        while (true) {
            if (!status.has("preparation")) throw new IOException("Agent preparation state is missing");
            String phase = status.getAsJsonObject("preparation").get("phase").getAsString();
            if ("ready".equals(phase)) return status;
            if ("failed".equals(phase)) throw new IOException("Agent preparation failed: " + (status.has("lastError") ? status.get("lastError").getAsString() : "restart the application"));
            if (System.nanoTime() > deadline) throw new IOException("Agent preparation is still running. Check service status before retrying.");
            Thread.sleep(100);
            try { status = com.google.gson.JsonParser.parseString(status()).getAsJsonObject(); }
            catch (RuntimeException invalid) { throw new IOException("Invalid Agent preparation response", invalid); }
        }
    }

    void disarmAfterRequest(String requestId) throws IOException, InterruptedException {
        boolean interrupted = Thread.interrupted();
        try {
            send("cancel-request", "POST", "", "", "", requestId);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    String disarm() throws IOException, InterruptedException {
        return send("disarm", "POST");
    }

    private String send(String action, String method) throws IOException, InterruptedException {
        return send(action, method, "", "", "", "");
    }

    private String send(String action, String method, String matchMethod, String path, String header, String value)
            throws IOException, InterruptedException {
        return send(action, method, matchMethod, path, header, value, java.util.Map.of());
    }

    String installProbe(String owner, String method, int line, int hits, int seconds) throws IOException, InterruptedException {
        if (!owner.matches("[A-Za-z_$][A-Za-z0-9_$.]*") || !method.matches("[A-Za-z_$][A-Za-z0-9_$]*")
            || line < -1 || line == 0 || hits < 1 || hits > 10000 || seconds < 1 || seconds > 3600)
            throw new IllegalArgumentException("Invalid snapshot probe parameters");
        return send("snapshot-probe", "POST", "", "", "", "", java.util.Map.of(
            "Class", owner, "Method", method, "Line", Integer.toString(line), "Hits", Integer.toString(hits), "Seconds", Integer.toString(seconds)));
    }

    String clearProbe() throws IOException, InterruptedException { return send("snapshot-probe-clear", "POST"); }

    private String send(String action, String method, String matchMethod, String path, String header, String value, java.util.Map<String, String> probe)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(endpoint() + "/" + action))
            .timeout(Duration.ofSeconds(3))
            .header("X-ReDebug-Token", settings.token);
        probe.forEach((key, entry) -> builder.header("X-ReDebug-Probe-" + key, entry));
        if (!settings.selectedAgentInstance.isEmpty()) builder.header("X-ReDebug-Instance", settings.selectedAgentInstance);
        if (!matchMethod.isEmpty()) builder.header("X-ReDebug-Method", matchMethod);
        if (!path.isEmpty()) builder.header("X-ReDebug-Path", path);
        if (!header.isEmpty()) builder.header("X-ReDebug-Match-Header", header);
        if (!value.isEmpty()) builder.header("X-ReDebug-Match-Value", value);
        HttpRequest request = "POST".equals(method)
            ? builder.POST(HttpRequest.BodyPublishers.noBody()).build()
            : builder.GET().build();
        HttpResponse<String> response;
        try {
            response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException exception) {
            throw new IOException(connectionHelp(), exception);
        }
        // Older Agents have no scoped cancellation endpoint. Never fall back to global disarm.
        if (response.statusCode() == 404 && "cancel-request".equals(action)) return "";
        if (response.statusCode() >= 400) {
            if (response.statusCode() == 403) throw new IOException("Agent token mismatch at " + endpoint()
                + ". Control this Agent from the project that launched it, or restart the application from this project. Sharing a recording directory does not grant control.");
            throw new IOException("Agent returned HTTP " + response.statusCode() + ": " + response.body());
        }
        if (!settings.selectedAgentInstance.isEmpty()) {
            try {
                com.google.gson.JsonObject identity = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
                if (!identity.has("instanceId") || !settings.selectedAgentInstance.equals(identity.get("instanceId").getAsString()))
                    throw new IOException("Selected Agent instance changed. Discover processes again before recording.");
            } catch (RuntimeException invalid) { throw new IOException("Invalid Agent identity response", invalid); }
        }
        return response.body();
    }

    String connectionHelp() {
        return "Cannot connect to ReDebug Agent at " + endpoint()
            + ". Use Discover processes to select a running target. Save settings, restart the Spring Boot process from an IDEA Java Run/Debug "
            + "configuration, and confirm its console contains '[ReDebug] Agent ready'.";
    }

    private String endpoint() {
        return "http://127.0.0.1:" + settings.controlPort;
    }

    private static final class DirectProxySelector extends ProxySelector {
        @Override
        public List<Proxy> select(URI uri) {
            return Collections.singletonList(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress address, IOException exception) {
        }
    }
}
