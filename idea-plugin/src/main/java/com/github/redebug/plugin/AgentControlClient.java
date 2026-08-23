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
    private final RecorderSettings.Data settings;
    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .proxy(new DirectProxySelector())
        .build();

    AgentControlClient(RecorderSettings.Data settings) {
        this.settings = settings;
    }

    String status() throws IOException, InterruptedException {
        return send("status", "GET");
    }

    String arm() throws IOException, InterruptedException {
        return send("arm", "POST");
    }

    String disarm() throws IOException, InterruptedException {
        return send("disarm", "POST");
    }

    private String send(String action, String method) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(endpoint() + "/" + action))
            .timeout(Duration.ofSeconds(3))
            .header("X-ReDebug-Token", settings.token);
        HttpRequest request = "POST".equals(method)
            ? builder.POST(HttpRequest.BodyPublishers.noBody()).build()
            : builder.GET().build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException exception) {
            throw new IOException(connectionHelp(), exception);
        }
        if (response.statusCode() >= 400) {
            throw new IOException("Agent returned HTTP " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }

    String connectionHelp() {
        return "Cannot connect to ReDebug Agent at " + endpoint()
            + ". Save settings, restart the Spring Boot process from an IDEA Java Run/Debug "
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
