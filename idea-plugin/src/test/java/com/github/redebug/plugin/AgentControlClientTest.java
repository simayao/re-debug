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
import static org.junit.Assert.*;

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
    public void snapshotProbeCarriesBoundsAndInstanceIdentity() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> owner = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/snapshot-probe", exchange -> {
            owner.set(exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Class"));
            assertEquals("123", exchange.getRequestHeaders().getFirst("X-ReDebug-Instance"));
            assertEquals("2", exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Hits"));
            byte[] response = "{\"instanceId\":\"123\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        RecorderSettings.Data settings = new RecorderSettings.Data(); settings.controlPort = server.getAddress().getPort(); settings.token = "test-token"; settings.selectedAgentInstance = "123";
        AgentControlClient client = new AgentControlClient(settings);
        client.installProbe("example.OrderService", "save", -1, 2, 30);
        assertEquals("example.OrderService", owner.get());
        try { client.installProbe("example.OrderService", "save", -1, 0, 30); fail("Unbounded probe must fail"); }
        catch (IllegalArgumentException expected) { }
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
    @Test public void preciseArmRequiresCapabilityAndSendsFilters() throws Exception {
        RecorderSettings.Data settings = new RecorderSettings.Data();
        settings.controlPort = server.getAddress().getPort();
        AgentControlClient client = new AgentControlClient(settings);
        try { client.arm("POST", "/orders", "X-ReDebug-Request-ID", "unique"); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("updated Agent")); }
        server.removeContext("/status");
        server.createContext("/status", exchange -> {
            byte[] data = "{\"protocolVersion\":1,\"capabilities\":[\"requestFilter\"]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length); exchange.getResponseBody().write(data); exchange.close();
        });
        java.util.concurrent.atomic.AtomicReference<String> filter = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/arm", exchange -> {
            filter.set(exchange.getRequestHeaders().getFirst("X-ReDebug-Method") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Path") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Header") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Value"));
            exchange.sendResponseHeaders(200, 0); exchange.close();
        });
        client.arm("POST", "/orders", "X-ReDebug-Request-ID", "unique");
        assertEquals("POST /orders X-ReDebug-Request-ID unique", filter.get());
    }
    @Test public void continuousRecordingRequiresCapabilityAndPreservesFilters() throws Exception {
        RecorderSettings.Data settings = new RecorderSettings.Data(); settings.controlPort = server.getAddress().getPort();
        settings.requestMethod = "POST"; settings.requestPath = "/orders";
        settings.requestHeader = "X-Test"; settings.requestHeaderValue = "matching";
        AgentControlClient client = new AgentControlClient(settings);
        assertThrows(IOException.class, client::startContinuous);
        server.removeContext("/status");
        server.createContext("/status", exchange -> {
            byte[] data = "{\"protocolVersion\":1,\"capabilities\":[\"continuousRecording\"]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length); exchange.getResponseBody().write(data); exchange.close();
        });
        java.util.concurrent.atomic.AtomicReference<String> captured = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/start", exchange -> {
            captured.set(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("X-ReDebug-Method") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Path") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Header") + " "
                + exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Value"));
            exchange.sendResponseHeaders(200, 0); exchange.close();
        });
        java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/disarm", exchange -> { stopped.set(true); exchange.sendResponseHeaders(200, 0); exchange.close(); });
        client.startContinuous(); assertEquals("POST POST /orders X-Test matching", captured.get());
        client.stopContinuous(); assertTrue(stopped.get());
    }

    @Test public void rejectsStaleSelectedInstanceAndSnapshotsSettingsForAnOperation() throws Exception {
        RecorderSettings.Data settings = new RecorderSettings.Data(); settings.controlPort = server.getAddress().getPort();
        settings.selectedAgentInstance = "expected-instance";
        AgentControlClient client = new AgentControlClient(settings);
        settings.selectedAgentInstance = ""; settings.controlPort = 1;
        IOException error = assertThrows(IOException.class, client::status);
        assertTrue(error.getMessage(), error.getMessage().contains("instance changed"));
    }
    @Test public void waitsForPreparationBeforeArmingAndKeepsInstanceIdentity() throws Exception {
        server.removeContext("/status");
        java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger(), prepares = new java.util.concurrent.atomic.AtomicInteger(), arms = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> identity = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.function.Function<String, String> body = phase -> "{\"instanceId\":\"fixture-instance\",\"protocolVersion\":1,\"capabilities\":[\"requestFilter\",\"prepareInstrumentation\"],\"state\":\"idle\",\"preparation\":{\"phase\":\""+phase+"\"}}";
        server.createContext("/status", exchange -> {
            String phase = prepares.get() == 0 ? "unprepared" : polls.incrementAndGet() >= 2 ? "ready" : "preparing";
            byte[] bytes = body.apply(phase).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.createContext("/prepare", exchange -> {
            identity.set(exchange.getRequestHeaders().getFirst("X-ReDebug-Instance")); prepares.incrementAndGet();
            byte[] bytes = body.apply("preparing").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.createContext("/arm", exchange -> { arms.incrementAndGet(); byte[] bytes = body.apply("ready").getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(polls.get()>=2 ? 200 : 409, bytes.length); exchange.getResponseBody().write(bytes); exchange.close(); });
        RecorderSettings.Data settings = new RecorderSettings.Data(); settings.controlPort = server.getAddress().getPort(); settings.selectedAgentInstance="fixture-instance";
        new AgentControlClient(settings).arm();
        assertEquals(1, prepares.get()); assertEquals(1, arms.get()); assertEquals("fixture-instance", identity.get());
    }
    @Test public void preparationFailureNeverSendsArm() throws Exception {
        server.removeContext("/status");
        String status = "{\"protocolVersion\":1,\"capabilities\":[\"requestFilter\",\"prepareInstrumentation\"],\"lastError\":\"unmodifiable class\",\"preparation\":{\"phase\":\"failed\"}}";
        server.createContext("/status", exchange -> { byte[] bytes=status.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close(); });
        server.createContext("/prepare", exchange -> { byte[] bytes=status.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close(); });
        java.util.concurrent.atomic.AtomicInteger arms = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/arm", exchange -> { arms.incrementAndGet();exchange.sendResponseHeaders(200,0);exchange.close(); });
        RecorderSettings.Data settings = new RecorderSettings.Data();settings.controlPort=server.getAddress().getPort();
        IOException failure = assertThrows(IOException.class, () -> new AgentControlClient(settings).arm());
        assertTrue(failure.getMessage().contains("unmodifiable class")); assertEquals(0,arms.get());
    }

}
