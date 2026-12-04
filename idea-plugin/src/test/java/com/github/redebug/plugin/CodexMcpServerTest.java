package com.github.redebug.plugin;

import com.google.gson.*;
import org.junit.Test;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import static org.junit.Assert.*;

public class CodexMcpServerTest {
    private static final CodexMcpServer.Backend BACKEND = new CodexMcpServer.Backend() {
        public JsonArray tools() { JsonArray tools = new JsonArray(); tools.add("test"); return tools; }
        public JsonElement call(String name, JsonObject args) { if (name.equals("fail")) throw new IllegalArgumentException("expected failure"); return args; }
    };
    private HttpResponse<String> post(CodexMcpServer server, String body, String token, boolean origin) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server.url())).timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (origin) request.header("Origin", "http://localhost");
        return HttpClient.newHttpClient().send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    @Test public void authenticatesAndRejectsBrowserRequests() throws Exception {
        try (var server = new CodexMcpServer(BACKEND)) {
            assertEquals(401, post(server, "{}", null, false).statusCode());
            assertEquals(401, post(server, "{}", "wrong", false).statusCode());
            assertEquals(403, post(server, "{}", server.token(), true).statusCode());
            assertTrue(server.configuration().contains(server.url()));
        }
    }
    @Test public void claudeConfigurationConnectsToTheAuthenticatedHttpEndpoint() throws Exception {
        try (var server = new CodexMcpServer(BACKEND)) {
            var config = JsonParser.parseString(server.claudeConfiguration()).getAsJsonObject()
                .getAsJsonObject("mcpServers").getAsJsonObject("redebug_idea");
            assertEquals("http", config.get("type").getAsString());
            var request = HttpRequest.newBuilder(URI.create(config.get("url").getAsString()))
                .header("Authorization", config.getAsJsonObject("headers").get("Authorization").getAsString())
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("test", JsonParser.parseString(response.body()).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonArray("tools").get(0).getAsString());
        }
    }
    @Test public void handlesMcpLifecycleToolsAndErrors() throws Exception {
        try (var server = new CodexMcpServer(BACKEND)) {
            String init = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}";
            JsonObject response = JsonParser.parseString(post(server, init, server.token(), false).body()).getAsJsonObject();
            assertEquals("2025-03-26", response.getAsJsonObject("result").get("protocolVersion").getAsString());
            assertEquals(202, post(server, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", server.token(), false).statusCode());
            response = JsonParser.parseString(post(server, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", server.token(), false).body()).getAsJsonObject();
            assertEquals("test", response.getAsJsonObject("result").getAsJsonArray("tools").get(0).getAsString());
            response = JsonParser.parseString(post(server, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"fail\"}}", server.token(), false).body()).getAsJsonObject();
            assertTrue(response.getAsJsonObject("result").get("isError").getAsBoolean());
            assertEquals(413, post(server, "x".repeat(65537), server.token(), false).statusCode());
            assertEquals(-32700, JsonParser.parseString(post(server, "invalid", server.token(), false).body()).getAsJsonObject().getAsJsonObject("error").get("code").getAsInt());
        }
    }
}
