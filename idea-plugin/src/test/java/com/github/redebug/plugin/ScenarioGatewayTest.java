package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ScenarioGatewayTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void authenticatesAndSummarizesScenarios() throws Exception {
        Path directory = folder.getRoot().toPath();
        String id = UUID.randomUUID().toString();
        JsonObject snapshot = snapshot(id);
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(id + ".json"), snapshot.toString());
        Files.writeString(directory.resolve("damaged.json"), "{not json");
        Files.writeString(directory.resolve("notes.txt"), "ignored");
        try (ScenarioGateway gateway = new ScenarioGateway(directory, (path, body) ->
                new ScenarioGateway.Result(200, new JsonObject()))) {
            String[] connection = gateway.connection().split(":");
            URI scenarios = URI.create("http://127.0.0.1:" + connection[0] + "/scenarios");
            String base = "http://127.0.0.1:" + connection[0];
            assertEquals(401, status(base + "/scenarios", base, "wrong", null, "GET"));
            assertEquals(404, status(base + "/other", base, connection[1], null, "GET"));
            assertEquals(405, status(base + "/scenarios", base, connection[1], "{}", "POST"));
            HttpResponse<String> response = send(base + "/scenarios", base, connection[1], null, "GET");
            assertEquals(200, response.statusCode());
            JsonObject list = JsonParser.parseString(response.body()).getAsJsonObject();
            assertEquals(1, list.getAsJsonArray("scenarios").size());
            JsonObject item = list.getAsJsonArray("scenarios").get(0).getAsJsonObject();
            assertEquals(id, item.get("id").getAsString());
            assertEquals(2, item.getAsJsonArray("pages").size());
            assertEquals(1, item.get("requests").getAsInt());
            assertEquals(1, item.get("frontendCalls").getAsInt());
            assertEquals(1, item.get("clicks").getAsInt());
            assertEquals(1, item.get("revision").getAsInt());

            URI scenario = URI.create(base + "/scenario/" + id);
            assertEquals(200, status(scenario.toString(), base, connection[1], null, "GET"));
            assertEquals(400, status(base + "/scenario/../etc/passwd", base, connection[1], null, "GET"));
            assertEquals(400, status(base + "/scenario/not-an-id", base, connection[1], null, "GET"));
            assertEquals(404, status(base + "/scenario/" + UUID.randomUUID(), base, connection[1], null, "GET"));
            response = send(scenario.toString(), base, connection[1], null, "GET");
            assertEquals(id, JsonParser.parseString(response.body()).getAsJsonObject().get("id").getAsString());
        }
    }

    @Test
    public void chainRechecksDuplicatesAcrossRefreshes() throws Exception {
        Path root = folder.getRoot().toPath();
        Path directory = folder.newFolder(".browser-scenarios").toPath();
        String id = UUID.randomUUID().toString();
        Files.writeString(directory.resolve(id + ".json"), """
            {"id":"%s","events":[{"type":"request","recordingId":"r0","method":"GET","url":"/get","at":1}]}
            """.formatted(id));
        int size = Integer.parseInt(System.getenv().getOrDefault("REDEBUG_INDEX_TEST_SIZE","2"));
        assertTrue(size >= 2 && size <= 10000);
        String template = """
            {"id":"r%d","request":{"method":"GET","url":"/get"},"pad":"%s"}
            """;
        String padding = "x".repeat(1024);
        for (int n=0; n<size; n++) {
            Path folder = Files.createDirectory(root.resolve("r"+n));
            Files.writeString(folder.resolve("recording.json"), template.formatted(n,padding));
        }
        Path other = root.resolve("r1/recording.json");
        try (var gateway = new ScenarioGateway(directory, (path, body) -> null)) {
            String[] connection = gateway.connection().split(":");
            String base = "http://127.0.0.1:" + connection[0];
            for (int n=0; n<4; n++) {
                if (n == 2) Files.writeString(other, template.formatted(0,""));
                if (n == 3) Files.writeString(other, template.formatted(1,padding));
                var response = send(base + "/chain/" + id, base, connection[1], null, "GET");
                assertEquals(200, response.statusCode());
                var rows = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("requests");
                assertEquals(n != 2, rows.get(0).getAsJsonObject().has("backend"));
            }
        }
    }

    @Test
    public void forwardsOpenBackendToTheNavigator() throws Exception {
        Path directory = folder.getRoot().toPath();
        try (ScenarioGateway gateway = new ScenarioGateway(directory, (path, body) -> {
            assertEquals("/openBackend", path);
            JsonObject result = new JsonObject();
            result.addProperty("opened", true);
            return new ScenarioGateway.Result(200, result);
        })) {
            String[] connection = gateway.connection().split(":");
            String base = "http://127.0.0.1:" + connection[0];
            HttpResponse<String> response = send(base + "/openBackend", base, connection[1],
                "{\"recordingId\":\"abc\"}", "POST");
            assertEquals(200, response.statusCode());
            assertTrue(JsonParser.parseString(response.body()).getAsJsonObject().get("opened").getAsBoolean());
            // A body that is not a JSON object is rejected without calling the navigator.
            assertEquals(400, status(base + "/openBackend", base, connection[1], "[1]", "POST"));
        }
    }

    private static JsonObject snapshot(String id) {
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("version", 1);
        snapshot.addProperty("id", id);
        snapshot.addProperty("revision", 1);
        snapshot.addProperty("startedAt", 1_700_000_000_000L);
        snapshot.addProperty("dropped", 0);
        var events = new com.google.gson.JsonArray();
        events.add(event("navigation", "https://app.example.com/orders"));
        events.add(event("request", "https://api.example.com/orders"));
        events.add(event("frontendCall", ""));
        events.add(event("click", ""));
        events.add(event("navigation", "https://app.example.com/settings"));
        snapshot.add("events", events);
        return snapshot;
    }

    private static JsonObject event(String type, String url) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        event.addProperty("at", 1_700_000_000_000L);
        if (!url.isEmpty()) event.addProperty("url", url);
        return event;
    }

    private static int status(String uri, String origin, String token, String body, String method) throws Exception {
        return send(uri, origin, token, body, method).statusCode();
    }

    private static HttpResponse<String> send(String uri, String host, String token, String body, String method) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(uri))
            .header("Authorization", "Bearer " + token);
        request = "POST".equals(method)
            ? request.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body))
            : request.GET();
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
