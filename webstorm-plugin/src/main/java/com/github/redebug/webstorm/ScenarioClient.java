package com.github.redebug.webstorm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** HTTP client for the IDEA-side scenario gateway ({@code port:token} connection string). */
final class ScenarioClient {
    private final int port;
    private final String token;
    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).build();

    ScenarioClient(int port, String token) {
        this.port = port;
        this.token = token;
    }

    /** @param connection {@code port:token} from the IDEA ReDebug panel. */
    static ScenarioClient parse(String connection) {
        String[] parts = connection.trim().split(":");
        if (parts.length != 2 || !parts[0].matches("[0-9]{1,5}") || !parts[1].matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Connection must be port:token from the IDEA ReDebug panel");
        int port = Integer.parseInt(parts[0]);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Port out of range");
        return new ScenarioClient(port, parts[1]);
    }

    JsonObject session() throws IOException, InterruptedException {
        return get("http://127.0.0.1:" + port + "/session");
    }

    JsonObject listScenarios() throws IOException, InterruptedException {
        return get("http://127.0.0.1:" + port + "/scenarios");
    }

    JsonObject loadScenario(String id) throws IOException, InterruptedException {
        if (!id.matches(ScenarioIds.ID)) throw new IllegalArgumentException("Invalid scenario ID");
        return get("http://127.0.0.1:" + port + "/scenario/" + id);
    }

    JsonObject chain(String id) throws IOException, InterruptedException {
        if (!id.matches(ScenarioIds.ID)) throw new IllegalArgumentException("Invalid scenario ID");
        return get("http://127.0.0.1:" + port + "/chain/" + id);
    }

    JsonObject openBackend(String recordingId, String requestId, boolean originalEntry) throws IOException, InterruptedException {
        return openBackend(recordingId, requestId, originalEntry,0,0);
    }

    JsonObject openBackend(String recordingId,String requestId,boolean originalEntry,long call,long sequence) throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        if (call>0) {
            body.addProperty("callId",call);
            body.addProperty("sequence",sequence);
        }
        if (originalEntry) body.addProperty("target", "root");
        if (!recordingId.isEmpty()) body.addProperty("recordingId", recordingId);
        if (!requestId.isEmpty()) body.addProperty("requestId", requestId);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/openBackend"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return parse(response, "openBackend");
    }

    private JsonObject get(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .header("Authorization", "Bearer " + token)
            .timeout(Duration.ofSeconds(20))
            .GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return parse(response, url);
    }

    private static JsonObject parse(HttpResponse<String> response, String action) throws IOException {
        if (response.statusCode() != 200) {
            String detail = response.body();
            try {
                JsonObject error = JsonParser.parseString(detail).getAsJsonObject();
                if (error.has("error")) detail = error.get("error").getAsString();
            } catch (RuntimeException ignored) { /* keep the raw body */ }
            throw new IOException("IDEA gateway returned " + response.statusCode() + " for " + action + ": " + detail);
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    /** Canonical UUID shape shared by scenario file names. */
    static final class ScenarioIds {
        static final String ID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
        private ScenarioIds() {}
    }
}
