package com.github.redebug.webstorm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WsMcpServerTest {
    @Test
    public void authenticatesAndServesTools() throws Exception {
        String[] tools = {"ws_scripts_list"};
        try (WsMcpServer server = new WsMcpServer(new WsMcpServer.Backend() {
            @Override public JsonArray tools() {
                JsonArray array = new JsonArray();
                JsonObject tool = new JsonObject();
                tool.addProperty("name", tools[0]);
                array.add(tool);
                return array;
            }

            @Override public JsonObject call(String name, JsonObject arguments) {
                JsonObject result = new JsonObject();
                result.addProperty("script", arguments.get("script").getAsString());
                return result;
            }
        })) {
            String url = server.url();
            String auth = "Bearer " + server.token();
            // Missing or wrong credentials are rejected before JSON-RPC dispatch.
            assertEquals(401, status(url, "", "{}"));
            assertEquals(403, status(url, auth, "{}", "http://localhost:1"));
            assertEquals(200, post(url, auth, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").statusCode());
            HttpResponse<String> response = post(url, auth, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"ws_scripts_list\",\"arguments\":{\"script\":\"dev:main\"}}}");
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonObject result = body.getAsJsonObject("result").getAsJsonArray("content")
                .get(0).getAsJsonObject();
            assertTrue(result.get("text").getAsString().contains("dev:main"));
            // Requests with an Origin header (browser context) are always refused.
            assertEquals(403, status(url, auth, "{}", "http://127.0.0.1"));
        }
    }

    private static int status(String url, String auth, String body, String... origin) throws Exception {
        HttpResponse<String> response = post(url, auth, body, origin);
        return response.statusCode();
    }

    private static HttpResponse<String> post(String url, String auth, String body, String... origin) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (!auth.isEmpty()) request.header("Authorization", auth);
        if (origin.length > 0) request.header("Origin", origin[0]);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
