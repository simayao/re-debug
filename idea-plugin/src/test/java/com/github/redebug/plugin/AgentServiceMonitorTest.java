package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class AgentServiceMonitorTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final List<HttpServer> servers = new ArrayList<>();
    @After public void stop() { servers.forEach(server -> server.stop(0)); }

    @Test public void scanReportsServicesIndependentlyAndRetainsFailureDetails() throws Exception {
        Path root = temporary.newFolder().toPath();
        Fixture orders = service(root, "Orders", "one", false), payment = service(root, "Payment", "two", false);
        try (AgentServiceMonitor monitor = new AgentServiceMonitor()) {
            List<AgentServiceMonitor.Service> rows = monitor.scan(root, settings());
            assertEquals(2, rows.size()); assertEquals("idle", rows.get(0).state());
            assertEquals("Orders-module", rows.get(0).endpoint().module());
            payment.token = "another-project";
            rows = monitor.scan(root, settings());
            assertEquals("idle", rows.get(0).state()); assertEquals("unavailable", rows.get(1).state());
            assertTrue(rows.get(1).detail().contains("token mismatch")); assertEquals(0, orders.arms.get());
        }
    }

    @Test public void preparedBatchKeepsTargetsCredentialsAndFiltersAndReportsPartialFailure() throws Exception {
        Path root = temporary.newFolder().toPath();
        Fixture busy = service(root, "Busy", "busy", true), orders = service(root, "Orders", "orders", false);
        RecorderSettings.Data settings = settings(); settings.requestPath = "/orders";
        var command = AgentServiceMonitor.command(List.of(busy.endpoint, orders.endpoint), settings, true);
        settings.token = "changed"; settings.controlPort = 1; settings.requestPath = "/wrong-service";
        List<AgentServiceMonitor.Result> result = command.call();
        assertFalse(result.get(0).success()); assertTrue(result.get(1).success());
        assertEquals(1, orders.arms.get()); assertEquals("/orders", orders.filter);
        assertEquals("armed", orders.state); assertEquals("recording", busy.state);
    }

    @Test public void restartedInstanceCannotConsumeAPreparedCommand() throws Exception {
        Fixture service = service(temporary.newFolder().toPath(), "Orders", "old-instance", false);
        var command = AgentServiceMonitor.command(List.of(service.endpoint), settings(), true);
        service.identity = "new-instance";
        List<AgentServiceMonitor.Result> results = command.call();
        assertFalse(results.get(0).success()); assertEquals(0, service.arms.get()); assertEquals("idle", service.state);
    }

    @Test public void manualPortIsDiscoveredButUnverifiedIdentityCannotBeControlled() throws Exception {
        Fixture service = service(temporary.newFolder().toPath(), "Manual", "manual", false);
        RecorderSettings.Data settings = settings(); settings.automaticControlPort = false; settings.controlPort = service.endpoint.port();
        try (AgentServiceMonitor monitor = new AgentServiceMonitor()) {
            List<AgentServiceMonitor.Service> rows = monitor.scan(temporary.newFolder().toPath(), settings);
            assertEquals(1, rows.size()); assertEquals("manual", rows.get(0).endpoint().instance());
            AgentEndpoint unknown = new AgentEndpoint(0, service.endpoint.port(), "", "Unknown", "", "");
            assertFalse(AgentServiceMonitor.command(List.of(unknown), settings, true).call().get(0).success());
            assertEquals(0, service.arms.get());
        }
    }

    @Test public void slowServiceDoesNotBlockOtherResultsAndFinalOrderIsStable() throws Exception {
        Path root = temporary.newFolder().toPath();
        Fixture slow = service(root, "Slow", "slow", false), fast = service(root, "Fast", "fast", false);
        slow.release = new java.util.concurrent.CountDownLatch(1);
        java.util.List<String> progress = new java.util.concurrent.CopyOnWriteArrayList<>();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var task = executor.submit(AgentServiceMonitor.command(List.of(slow.endpoint, fast.endpoint), settings(), "disarm", item -> {
                progress.add(item.endpoint().name());
                if (item.endpoint().equals(fast.endpoint)) slow.release.countDown();
            }));
            List<AgentServiceMonitor.Result> results = task.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(List.of("Fast", "Slow"), progress);
            assertEquals(slow.endpoint, results.get(0).endpoint());
            assertEquals(fast.endpoint, results.get(1).endpoint());
            assertTrue(results.stream().allMatch(AgentServiceMonitor.Result::success));
        } finally { slow.release.countDown(); executor.shutdownNow(); }
    }

    private static RecorderSettings.Data settings() { RecorderSettings.Data data = new RecorderSettings.Data(); data.token = "test-token"; return data; }
    private Fixture service(Path root, String name, String instance, boolean busy) throws Exception {
        Fixture fixture = new Fixture(); fixture.identity = instance; fixture.state = busy ? "recording" : "idle";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); servers.add(server);
        fixture.endpoint = new AgentEndpoint(ProcessHandle.current().pid(), server.getAddress().getPort(), instance, name, name + "-module", name + "Application");
        server.createContext("/", exchange -> {
            if (fixture.release != null && exchange.getRequestURI().getPath().equals("/disarm")) {
                try { fixture.release.await(4, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); exchange.close(); return; }
            }
            String expected = exchange.getRequestHeaders().getFirst("X-ReDebug-Instance");
            int code = 200;
            if (!fixture.token.equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Token"))) code = 403;
            else if (expected != null && !fixture.identity.equals(expected)) code = 409;
            else if (exchange.getRequestURI().getPath().equals("/arm")) {
                if (fixture.state.equals("recording")) code = 409;
                else { fixture.arms.incrementAndGet(); fixture.state = "armed"; fixture.filter = exchange.getRequestHeaders().getFirst("X-ReDebug-Path"); }
            } else if (exchange.getRequestURI().getPath().equals("/disarm")) fixture.state = "idle";
            byte[] response = ("{\"instanceId\":\"" + fixture.identity + "\",\"processId\":\"" + ProcessHandle.current().pid()
                + "\",\"protocolVersion\":1,\"capabilities\":[\"requestFilter\"],\"state\":\"" + fixture.state + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        Properties properties = new Properties(); properties.setProperty("pid", Long.toString(fixture.endpoint.pid()));
        properties.setProperty("port", Integer.toString(fixture.endpoint.port())); properties.setProperty("instance", instance);
        properties.setProperty("name", name); properties.setProperty("module", name + "-module"); properties.setProperty("mainClass", name + "Application");
        Path file = Files.createDirectories(root.resolve(".agents")).resolve(instance + ".properties");
        try (var out = Files.newOutputStream(file)) { properties.store(out, "fixture"); }
        return fixture;
    }
    private static class Fixture {
        AgentEndpoint endpoint; volatile String identity, state, filter, token = "test-token";
        volatile java.util.concurrent.CountDownLatch release;
        final AtomicInteger arms = new AtomicInteger();
    }
}
