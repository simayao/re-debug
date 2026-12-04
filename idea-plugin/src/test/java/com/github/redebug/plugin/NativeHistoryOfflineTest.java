package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.frame.*;
import com.intellij.xdebugger.frame.presentation.XValuePresentation;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.Icon;

/** Records real H2/HTTP effects once, terminates the target, then exercises the native debugger. */
public class NativeHistoryOfflineTest extends BasePlatformTestCase {
    public void testNativeBrowsingNeverRepeatsDatabaseOrHttpEffects() throws Exception {
        Path root = Files.createTempDirectory("native-history-effects");
        AtomicInteger requests = new AtomicInteger(), controls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/business", exchange -> {
            requests.incrementAndGet(); byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.createContext("/", exchange -> { controls.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close(); });
        server.start();
        XDebugSession session = null;
        try {
            Path output = Files.createDirectory(root.resolve("recordings"));
            String database = "jdbc:h2:" + root.resolve("effects");
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/business";
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            String options = "output64=" + encoder.encodeToString(output.toString().getBytes(StandardCharsets.UTF_8))
                + ";include64=" + encoder.encodeToString("com.github.redebug.historyfixture.business".getBytes(StandardCharsets.UTF_8))
                + ";port=0;token=native-offline-test";
            Path log = root.resolve("probe.log");
            Process target = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xverify:all", "-javaagent:" + System.getProperty("redebug.history.agentJar") + "=" + options,
                "-cp", System.getProperty("redebug.history.classpath"), "com.github.redebug.agent.HistoryRecordingProbe", database, url)
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertTrue(target.waitFor(30, TimeUnit.SECONDS));
                assertEquals(Files.readString(log), 0, target.exitValue());
            } finally { target.destroyForcibly(); }
            assertFalse(target.isAlive());
            assertEffects(database, requests, controls);
            Path recording;
            try (var paths = Files.list(output)) { recording = paths.filter(path -> Files.isRegularFile(path.resolve("recording.json"))).findFirst().orElseThrow(); }
            HistorySession history = new HistorySession(new HistoryIndex(new RecordingRepository().open(recording)));
            assertTrue(history.index.all.size() > 20);
            session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("Native offline integration", null,
                new XDebugProcessStarter() {
                    @Override public XDebugProcess start(XDebugSession value) { return new HistoryDebugProcess(value, history); }
                });
            HistoryDebugProcess process = (HistoryDebugProcess) session.getDebugProcess();
            awaitPosition(session, history.cursor().snapshotId);
            int read = 0;
            for (FrameSnapshot snapshot : history.index.all) {
                assertTrue(process.jump(snapshot.snapshotId));
                awaitPosition(session, snapshot.snapshotId);
                for (XExecutionStack stack : session.getSuspendContext().getExecutionStacks()) {
                    List<XStackFrame> frames = new ArrayList<>();
                    stack.computeStackFrames(0, new XExecutionStack.XStackFrameContainer() {
                        public boolean isObsolete() { return false; }
                        public void errorOccurred(String message) { fail(message); }
                        public void addStackFrames(List<? extends XStackFrame> batch, boolean last) { frames.addAll(batch); }
                    });
                    for (XStackFrame frame : frames) {
                        session.setCurrentStackFrame(stack, frame);
                        assertNull(frame.getEvaluator());
                        NativeNode node = new NativeNode(0);
                        frame.computeChildren(node);
                        long deadline = System.nanoTime() + 5_000_000_000L;
                        while (!node.complete && System.nanoTime() < deadline) {
                            PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(1);
                        }
                        assertTrue("Recorded variables did not finish loading", node.complete);
                        read += node.values;
                    }
                }
            }
            assertTrue("Native Variables were never populated", read > 20);
            process.navigate(HistorySession::last); process.navigate(HistorySession::first);
            process.navigate(historySession -> historySession.move(1)); process.navigate(HistorySession::back);
            process.startStepInto(null); process.startStepOver(null); process.startStepOut(null); process.resume((XSuspendContext) null);
            assertEffects(database, requests, controls);
            session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertNull(process.controller().view());
            assertEffects(database, requests, controls);
        } finally {
            if (session != null) {
                session.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor());
            }
            server.stop(0);
            try (var files = Files.walk(root)) { for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    private static void awaitPosition(XDebugSession session, long id) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (session.getSuspendContext() instanceof HistorySuspendContext context && context.snapshotId == id
                && ((HistoryDebugProcess) session.getDebugProcess()).controller().isCurrent(context.version)) return;
            Thread.sleep(10);
        }
        fail("Native position was not published: " + id);
    }
    private static void assertEffects(String database, AtomicInteger requests, AtomicInteger controls) throws SQLException {
        assertEquals(1, requests.get()); assertEquals(0, controls.get());
        try (Connection connection = DriverManager.getConnection(database); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*), SUM(id) FROM events")) {
            assertTrue(rows.next()); assertEquals(1, rows.getInt(1)); assertEquals(3, rows.getInt(2));
        }
    }
    static final class NativeNode implements XCompositeNode {
        final int depth;
        int values;
        volatile boolean complete;
        NativeNode(int depth) { this.depth = depth; }
        public boolean isObsolete() { return false; }
        public void addChildren(XValueChildrenList children, boolean last) {
            for (XValueGroup group : children.getTopGroups()) { NativeNode child = new NativeNode(depth + 1); group.computeChildren(child); values += child.values; }
            for (int i = 0; i < children.size(); i++) {
                XValue value = children.getValue(i); values++;
                assertNull(value.getModifier()); assertNull(value.getInstanceEvaluator());
                value.computePresentation(new XValueNode() {
                    public boolean isObsolete() { return false; }
                    public void setPresentation(Icon icon, String type, String text, boolean hasChildren) {
                        if (hasChildren && depth < 5) { NativeNode node = new NativeNode(depth + 1); value.computeChildren(node); values += node.values; }
                    }
                    public void setPresentation(Icon icon, XValuePresentation presentation, boolean children) { fail("Unexpected presentation overload"); }
                    public void setFullValueEvaluator(XFullValueEvaluator evaluator) { fail("Unexpected live value evaluator"); }
                }, XValuePlace.TREE);
            }
            complete = last;
        }
        public void tooManyChildren(int remaining) {}
        public void setAlreadySorted(boolean sorted) {}
        public void setErrorMessage(String message) { if (!message.contains("depth limit")) fail(message); }
        public void setErrorMessage(String message, XDebuggerTreeNodeHyperlink link) { setErrorMessage(message); }
        public void setMessage(String message, Icon icon, com.intellij.ui.SimpleTextAttributes attributes, XDebuggerTreeNodeHyperlink link) {}
    }
}
