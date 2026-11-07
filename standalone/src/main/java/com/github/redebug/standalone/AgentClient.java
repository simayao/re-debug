package com.github.redebug.standalone;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;

final class AgentClient {
    private static final Set<String> ACTIONS = Set.of("status", "prepare", "arm", "start", "disarm", "snapshot-probe-clear");
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).proxy(new ProxySelector() {
        @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
    }).build();

    JsonObject send(LocalTargets.Target target, String token, String action) throws IOException, InterruptedException {
        return send(target, token, action, CaptureFilter.ANY);
    }

    private JsonObject send(LocalTargets.Target target, String token, String action, CaptureFilter filter) throws IOException, InterruptedException {
        if (!ACTIONS.contains(action)) throw new IllegalArgumentException("Unknown Agent action");
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.port() + "/" + action))
            .timeout(Duration.ofSeconds(4)).header("X-ReDebug-Token", token);
        if (!target.instance().isEmpty()) builder.header("X-ReDebug-Instance", target.instance());
        if (!filter.method().isEmpty()) builder.header("X-ReDebug-Method", filter.method());
        if (!filter.path().isEmpty()) builder.header("X-ReDebug-Path", filter.path());
        if (!filter.header().isEmpty()) builder.header("X-ReDebug-Match-Header", filter.header());
        if (!filter.value().isEmpty()) builder.header("X-ReDebug-Match-Value", filter.value());
        HttpResponse<String> response = client.send(action.equals("status") ? builder.GET().build() : builder.POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) throw new IOException("Agent HTTP " + response.statusCode() + ": " + response.body());
        try {
            JsonObject value = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!value.has("instanceId") || value.get("instanceId").getAsString().isBlank()
                || (!target.instance().isEmpty() && !target.instance().equals(value.get("instanceId").getAsString())))
                throw new IOException("Agent instance changed; refresh the target list");
            if (!value.has("protocolVersion") || value.get("protocolVersion").getAsInt() != 1)
                throw new IOException("Unsupported Agent protocol");
            return value;
        } catch (IllegalStateException | UnsupportedOperationException | com.google.gson.JsonParseException invalid) {
            throw new IOException("Invalid Agent response", invalid);
        }
    }

    JsonObject setProbe(LocalTargets.Target target, String token, String owner, String method, int line, long hits, long seconds) throws IOException, InterruptedException {
        if (target.instance().isEmpty()) throw new IllegalArgumentException("Agent identity required");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.port() + "/snapshot-probe"))
            .timeout(Duration.ofSeconds(4)).header("X-ReDebug-Token", token).header("X-ReDebug-Instance", target.instance())
            .header("X-ReDebug-Probe-Class", owner).header("X-ReDebug-Probe-Method", method)
            .header("X-ReDebug-Probe-Line", Integer.toString(line)).header("X-ReDebug-Probe-Hits", Long.toString(hits))
            .header("X-ReDebug-Probe-Seconds", Long.toString(seconds)).POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("Agent HTTP " + response.statusCode() + ": " + response.body());
        try {
            JsonObject result = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!target.instance().equals(result.get("instanceId").getAsString())) throw new IOException("Agent instance changed");
            return result;
        } catch (RuntimeException invalid) { throw new IOException("Invalid Agent response", invalid); }
    }

    JsonObject capture(LocalTargets.Target target, String token, String action) throws IOException, InterruptedException {
        return capture(target, token, action, CaptureFilter.ANY);
    }

    JsonObject capture(LocalTargets.Target target, String token, String action, CaptureFilter filter) throws IOException, InterruptedException {
        if (!"arm".equals(action) && !"start".equals(action)) throw new IllegalArgumentException("Invalid capture action");
        JsonObject status = send(target, token, "status");
        if (!status.has("capabilities") || !status.getAsJsonArray("capabilities").contains(new JsonPrimitive(action.equals("start") ? "continuousRecording" : "requestFilter")))
            throw new IOException("Agent does not support this recording mode");
        if (status.has("preparation") && !"ready".equals(status.getAsJsonObject("preparation").get("phase").getAsString())) {
            status = send(target, token, "prepare");
            long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
            while (!"ready".equals(status.getAsJsonObject("preparation").get("phase").getAsString())) {
                if ("failed".equals(status.getAsJsonObject("preparation").get("phase").getAsString())) throw new IOException("Preparation failed: " + status.get("lastError"));
                if (System.nanoTime() >= deadline) throw new IOException("Preparation timed out; check status before retrying");
                Thread.sleep(100);
                status = send(target, token, "status");
            }
        }
        return send(target, token, action, filter);
    }
}
