package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class ControllerRequestSupportTest {
    @Test public void sendsFreshRequestWithCorrelationAndQuery() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> received = new AtomicReference<>();
        server.createContext("/api/orders/42", exchange -> {
            received.set(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Request-ID") + " "
                + exchange.getRequestHeaders().getFirst("Authorization") + " "
                + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "created".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            var request = ControllerRequestSupport.request("POST", "http://127.0.0.1:"
                + server.getAddress().getPort() + "/api/orders/42?q=a%2Fb",
                "Content-Type: application/json\nAuthorization: Bearer test", "{\"amount\":10}", "unique-id");
            assertEquals("HTTP 201\n\ncreated", RequestReplayer.send(request));
            assertEquals("POST /api/orders/42?q=a%2Fb unique-id Bearer test {\"amount\":10}", received.get());
        } finally { server.stop(0); }
    }

    @Test public void rejectsAmbiguousOrInvalidRequests() {
        for (String url : new String[]{"file:///tmp/test", "http://user:pass@localhost/a", "http://localhost/a#fragment", "http://localhost/{id}"}) {
            assertThrows(IllegalArgumentException.class, () -> ControllerRequestSupport.request("GET", url, "", "", ""));
        }
        assertThrows(IllegalArgumentException.class, () -> ControllerRequestSupport.request("GET", "http://localhost/", "invalid", "", ""));
        assertThrows(IllegalArgumentException.class, () -> ControllerRequestSupport.request("GET", "http://localhost/", "X-ReDebug-Request-ID: override", "", "generated"));
    }

    @Test public void joinsControllerAndMethodPaths() {
        assertEquals("/credit/apply", ControllerEndpoints.join("/credit/", "/apply"));
        assertEquals("/credit/apply", ControllerEndpoints.join("credit", "apply"));
        assertEquals("/", ControllerEndpoints.join("", ""));
    }
}
