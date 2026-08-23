package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public final class AgentControlClientTest {
    private ProxySelector originalProxySelector;
    private HttpServer server;

    @Before
    public void setUp() throws IOException {
        originalProxySelector = ProxySelector.getDefault();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/status", exchange -> {
            byte[] response = "{\"state\":\"idle\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
    }

    @After
    public void tearDown() {
        ProxySelector.setDefault(originalProxySelector);
        if (server != null) server.stop(0);
    }

    @Test
    public void loopbackControlConnectionBypassesTheSystemProxy() throws Exception {
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return Collections.singletonList(new Proxy(
                    Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 1)));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException exception) {
            }
        });

        RecorderSettings.Data settings = new RecorderSettings.Data();
        settings.controlPort = server.getAddress().getPort();
        settings.token = "test-token";

        assertEquals("{\"state\":\"idle\"}", new AgentControlClient(settings).status());
    }
}
