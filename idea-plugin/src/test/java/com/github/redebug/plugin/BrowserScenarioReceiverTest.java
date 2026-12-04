package com.github.redebug.plugin;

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

public class BrowserScenarioReceiverTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void authenticatesExtensionAndIgnoresAnOlderRetry() throws Exception {
        Path directory = folder.getRoot().toPath();
        try (var receiver = new BrowserScenarioReceiver(directory)) {
            String[] connection = receiver.connection().split(":");
            String id = UUID.randomUUID().toString();
            String origin = "chrome-extension://aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            String base = "{\"version\":1,\"id\":\"" + id + "\",\"events\":[],\"revision\":";
            URI uri = URI.create("http://127.0.0.1:" + connection[0] + "/scenario");
            assertEquals(403, send(uri, "http://localhost", connection[1], base + "1}"));
            assertEquals(401, send(uri, origin, "invalid", base + "1}"));
            assertEquals(204, send(uri, origin, connection[1], base + "2}"));
            assertEquals(204, send(uri, origin, connection[1], base + "1}"));
            assertEquals(403, send(uri, "chrome-extension://bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", connection[1], base + "3}"));
            assertEquals(base + "2}", Files.readString(directory.resolve(id + ".json")));
        }
    }

    private static int send(URI uri, String origin, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri).header("Origin", origin)
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
