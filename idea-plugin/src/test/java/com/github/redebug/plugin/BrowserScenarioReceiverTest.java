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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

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

    @Test
    public void reusesPersistedPortAndTokenAndNotifiesListener() throws Exception {
        Path directory = folder.getRoot().toPath();
        BlockingQueue<Path> received = new LinkedBlockingQueue<>();
        int port;
        String token;
        try (var first = new BrowserScenarioReceiver(directory, 0, null, received::offer)) {
            String[] connection = first.connection().split(":");
            port = Integer.parseInt(connection[0]);
            token = connection[1];
            String body = "{\"version\":1,\"id\":\"" + UUID.randomUUID() + "\",\"events\":[],\"revision\":1}";
            assertEquals(204, send(URI.create("http://127.0.0.1:" + port + "/scenario"),
                "chrome-extension://aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", token, body));
            assertEquals(directory.resolve(Files.list(directory).findFirst().orElseThrow().getFileName()), received.poll(5, TimeUnit.SECONDS));
        }
        try (var second = new BrowserScenarioReceiver(directory, port, token, null)) {
            assertEquals(port + ":" + token, second.connection());
            String body = "{\"version\":1,\"id\":\"" + UUID.randomUUID() + "\",\"events\":[],\"revision\":1}";
            assertEquals(204, send(URI.create("http://127.0.0.1:" + port + "/scenario"),
                "chrome-extension://aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", token, body));
        }
    }

    @Test
    public void rejectsAnInvalidPersistedToken() throws Exception {
        Path directory = folder.getRoot().toPath();
        try (var receiver = new BrowserScenarioReceiver(directory, 0, "not-a-token", null)) {
            assertTrue(receiver.connection().split(":")[1].matches("[a-f0-9]{64}"));
        }
    }

    private static int send(URI uri, String origin, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri).header("Origin", origin)
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
