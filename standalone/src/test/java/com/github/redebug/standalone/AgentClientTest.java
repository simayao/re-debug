package com.github.redebug.standalone;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AgentClientTest {
    @Test void preparesBeforeArmingAndVerifiesIdentity() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicBoolean ready = new AtomicBoolean();
        AtomicInteger armed = new AtomicInteger();
        server.createContext("/", exchange -> {
            String action = exchange.getRequestURI().getPath();
            if (!"secret".equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Token"))) {
                exchange.sendResponseHeaders(403, -1); exchange.close(); return;
            }
            if (action.equals("/prepare")) ready.set(true);
            if (action.equals("/arm")) armed.incrementAndGet();
            String result = "{\"protocolVersion\":1,\"instanceId\":\"one\",\"capabilities\":[\"requestFilter\"],\"preparation\":{\"phase\":\"" + (ready.get() ? "ready" : "unprepared") + "\"}}";
            byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try {
            var target = new LocalTargets.Target(1, server.getAddress().getPort(), "one", "sample", "");
            AgentClient client = new AgentClient();
            var discovered = client.send(new LocalTargets.Target(0, target.port(), "", "remote", ""), "secret", "status");
            assertEquals("one", discovered.get("instanceId").getAsString());
            client.capture(target, "secret", "arm");
            assertTrue(ready.get());
            assertEquals(1, armed.get());
            assertThrows(IOException.class, () -> client.send(new LocalTargets.Target(1, target.port(), "other", "sample", ""), "secret", "status"));
            assertThrows(IOException.class, () -> client.send(target, "wrong", "status"));
        } finally { server.stop(0); }
    }
}
