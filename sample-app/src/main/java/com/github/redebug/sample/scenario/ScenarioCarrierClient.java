package com.github.redebug.sample.scenario;

import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/** A counted loopback HTTP service, so tests never contact a real carrier. */
@Component
public class ScenarioCarrierClient {
    private final AtomicInteger requests = new AtomicInteger();
    private final HttpServer stub;
    public ScenarioCarrierClient() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/book", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (!"POST".equals(exchange.getRequestMethod())) { exchange.sendResponseHeaders(405, -1); exchange.close(); return; }
            String reference = "carrier-" + requests.incrementAndGet();
            byte[] response = reference.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response); exchange.close();
        });
        stub.start();
    }
    public String book(String orderId, String region, long amount) throws IOException {
        URL target = new URL("http://127.0.0.1:" + stub.getAddress().getPort() + "/book");
        HttpURLConnection connection = (HttpURLConnection) target.openConnection();
        connection.setConnectTimeout(2000); connection.setReadTimeout(2000);
        connection.setRequestMethod("POST"); connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "text/plain; charset=UTF-8");
        try {
            try (var output = connection.getOutputStream()) {
                output.write((orderId + ":" + region + ":" + amount).getBytes(StandardCharsets.UTF_8));
            }
            if (connection.getResponseCode() != 200) throw new IOException("Local carrier rejected booking");
            try (var input = connection.getInputStream()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
        } finally { connection.disconnect(); }
    }
    public int requests() { return requests.get(); }
    @PreDestroy public void close() { stub.stop(0); }
}
