package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import javax.swing.*;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class OfflineHistoryIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void realRecordingRemainsInspectableAfterTargetExitWithoutRepeatingEffects() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger controls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/business", exchange -> {
            requests.incrementAndGet(); byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        // An unexpected request to an Agent-shaped endpoint is also a test failure.
        for (String route : List.of("/status", "/arm", "/disarm")) server.createContext(route, exchange -> {
            controls.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close();
        });
        server.start();
        HistoryDebugPanel[] panel = new HistoryDebugPanel[1];
        try {
            Path output = temporary.newFolder("recordings").toPath();
            String database = "jdbc:h2:" + temporary.getRoot().toPath().resolve("effects");
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/business";
            Path log = temporary.getRoot().toPath().resolve("probe.log");
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            String options = "output64=" + encoder.encodeToString(output.toString().getBytes(StandardCharsets.UTF_8))
                + ";include64=" + encoder.encodeToString("com.github.redebug.historyfixture.business".getBytes(StandardCharsets.UTF_8))
                + ";port=0;token=offline-test";
            Process target = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xverify:all", "-javaagent:" + System.getProperty("redebug.history.agentJar") + "=" + options,
                "-cp", System.getProperty("redebug.history.classpath"),
                "com.github.redebug.agent.HistoryRecordingProbe", database, url)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertTrue("target timeout", target.waitFor(30, TimeUnit.SECONDS));
                String logs = Files.readString(log);
                assertEquals(logs, 0, target.exitValue()); assertTrue(logs, logs.contains("HISTORY_PROBE_OK"));
                assertFalse(logs, logs.contains("Cannot instrument"));
            } finally { target.destroyForcibly(); }
            assertFalse(target.isAlive()); assertEquals(1, requests.get()); assertDatabase(database);
            Path recording;
            try (java.util.stream.Stream<Path> paths = Files.list(output)) { recording = paths.filter(path -> Files.isRegularFile(path.resolve("recording.json"))).findFirst().orElseThrow(); }
            String interactions = Files.readString(recording.resolve("interactions.jsonl"));
            assertTrue(interactions, interactions.contains("JDBC_RESULT"));
            assertTrue(interactions, interactions.contains("jdbc-fresh-value"));
            assertFalse(interactions, interactions.contains("jdbc-stale-parameter"));
            CountDownLatch loaded = new CountDownLatch(1);
            AtomicInteger navigations = new AtomicInteger();
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new HistoryDebugPanel(new HistoryDebugPanel.SourceNavigation() {
                    public String navigate(CallNode call, int line) { navigations.incrementAndGet(); return "test source"; }
                    public void clear() {}
                }, ignored -> {});
                panel[0].open(recording, trace -> loaded.countDown());
            });
            assertTrue("history failed to load", loaded.await(10, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                HistorySession session = panel[0].session();
                assertNotNull(session); assertTrue(session.index.all.size() > 20);
                assertTrue(session.index.trace.calls.values().stream().anyMatch(call -> call.failed));
                assertTrue(session.index.trace.calls.values().stream().anyMatch(call -> call.className.endsWith("HistoryRepository")));
                assertTrue(session.index.trace.calls.values().stream().map(call -> call.threadId).distinct().count() >= 2);
                FrameSnapshot middle = session.index.all.get(session.index.all.size() / 2);
                panel[0].last(); panel[0].jump(middle.snapshotId);
                assertEquals(middle.snapshotId, panel[0].session().cursor().snapshotId);
                for (HistoryIndex.StackLayer layer : session.index.stack(middle)) panel[0].observe(layer.callId);
                assertTrue(panel[0].provenance().contains("snapshot #") || panel[0].provenance().contains("not captured"));
                for (int i = 0; i < 20; i++) {
                    panel[0].getActionMap().get("previous").actionPerformed(new ActionEvent(panel[0], 0, ""));
                    panel[0].getActionMap().get("next").actionPerformed(new ActionEvent(panel[0], 0, ""));
                }
                expandTrees(panel[0]);
            });
            assertTrue(navigations.get() > 10);
            // Reopen the same local record after the target has exited.
            CountDownLatch reopened = new CountDownLatch(1);
            SwingUtilities.invokeAndWait(() -> panel[0].open(recording, trace -> reopened.countDown()));
            assertTrue(reopened.await(10, TimeUnit.SECONDS));
            assertEquals(1, requests.get()); assertEquals(0, controls.get()); assertDatabase(database);
        } finally {
            if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close);
            server.stop(0);
        }
    }
    private static void assertDatabase(String database) throws SQLException {
        try (Connection connection = DriverManager.getConnection(database); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*), SUM(id) FROM events")) {
            assertTrue(result.next()); assertEquals(1, result.getInt(1)); assertEquals(3, result.getInt(2));
        }
    }
    private static void expandTrees(Container parent) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JTree tree) for (int row = 0; row < Math.min(100, tree.getRowCount()); row++) tree.expandRow(row);
            if (child instanceof Container container) expandTrees(container);
        }
    }
}
