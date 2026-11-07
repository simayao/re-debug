package com.github.redebug.plugin;

import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import javax.swing.*;
import java.awt.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

public class ServiceMonitorPanelTest {
    @Test public void refreshKeepsProcessIdentitySelectionAndHiddenControlsCannotSendCommands() throws Exception {
        Path root = Files.createTempDirectory("redebug-services-ui");
        List<HttpServer> servers = new ArrayList<>();
        ServiceMonitorPanel[] panel = new ServiceMonitorPanel[1]; JTable[] table = new JTable[1];
        AtomicInteger commands = new AtomicInteger();
        AtomicInteger available = new AtomicInteger();
        AtomicBoolean settingsValid = new AtomicBoolean(true);
        try {
            AtomicReference<String> lastRecording = fixture(root, "Orders", "orders", servers, commands);
            fixture(root, "Payments", "payments", servers, commands);
            RecorderSettings.Data settings = new RecorderSettings.Data(); settings.token = "test";
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new ServiceMonitorPanel(() -> root, () -> settings, settingsValid::get, ignored -> {}, available::incrementAndGet);
                table[0] = find(panel[0], JTable.class, null); panel[0].setActive(true);
            });
            await(() -> table[0].getRowCount() == 2);
            SwingUtilities.invokeAndWait(() -> {
                table[0].getRowSorter().toggleSortOrder(0); table[0].getRowSorter().toggleSortOrder(0);
                table[0].setRowSelectionInterval(0, 1);
                assertEquals(Set.of("orders", "payments"), new HashSet<>(panel[0].selected().stream().map(AgentEndpoint::instance).toList()));
            });
            assertEquals(0, available.get());
            lastRecording.set("new-order-recording");
            SwingUtilities.invokeAndWait(() -> panel[0].refresh(false));
            await(() -> available.get() == 1);
            assertEquals(0, commands.get());
            // Restarted service has the same display name but a new instance identity.
            Files.delete(root.resolve(".agents/payments.properties"));
            fixture(root, "Payments", "new-payments", servers, commands);
            SwingUtilities.invokeAndWait(() -> panel[0].refresh(false));
            await(() -> panel[0].selected().size() == 1 && panel[0].selected().get(0).instance().equals("orders"));
            SwingUtilities.invokeAndWait(() -> find(panel[0], JButton.class, "Record all services").doClick());
            await(() -> commands.get() == 2);
            await(() -> find(panel[0], JButton.class, "Start continuous recording").isEnabled());
            // Wait for the command's follow-up scan before sending the next command.
            await(() -> table[0].getValueAt(table[0].getSelectedRow(), 4).equals("armed"));
            SwingUtilities.invokeAndWait(() -> find(panel[0], JButton.class, "Start continuous recording").doClick());
            await(() -> commands.get() == 3);
            await(() -> table[0].getValueAt(table[0].getSelectedRow(), 4).equals("continuous"));
            settingsValid.set(false); // Stopping must work even if current settings drafts are invalid.
            SwingUtilities.invokeAndWait(() -> find(panel[0], JButton.class, "Stop recording").doClick());
            await(() -> commands.get() == 4);
            await(() -> table[0].getValueAt(table[0].getSelectedRow(), 4).equals("idle"));
            SwingUtilities.invokeAndWait(() -> {
                panel[0].setActive(false);
                find(panel[0], JButton.class, "Record all services").doClick();
                find(panel[0], JButton.class, "Disarm all services").doClick();
                panel[0].refresh(false);
            });
            Thread.sleep(150);
            assertEquals(4, commands.get());
            SwingUtilities.invokeAndWait(() -> {
                panel[0].setSize(800, 440); layout(panel[0]);
                assertTrue(table[0].getParent().getHeight() > 40);
                var preview = new java.awt.image.BufferedImage(800, 440, java.awt.image.BufferedImage.TYPE_INT_RGB);
                var graphics = preview.createGraphics(); panel[0].printAll(graphics); graphics.dispose();
                try {
                    Path image = Path.of("build/reports/multi-service-ui.png"); Files.createDirectories(image.getParent());
                    javax.imageio.ImageIO.write(preview, "png", image.toFile());
                } catch (Exception failure) { throw new RuntimeException(failure); }
            });
        } finally {
            if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close);
            servers.forEach(server -> server.stop(0));
            try (var paths = Files.walk(root)) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }

    private static AtomicReference<String> fixture(Path root, String name, String instance, List<HttpServer> servers, AtomicInteger commands) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); servers.add(server);
        AtomicReference<String> state = new AtomicReference<>("idle");
        AtomicReference<String> lastRecording = new AtomicReference<>("");
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/start")) { state.set("continuous"); commands.incrementAndGet(); }
            if (exchange.getRequestURI().getPath().equals("/arm")) { state.set("armed"); commands.incrementAndGet(); }
            if (exchange.getRequestURI().getPath().equals("/disarm")) { state.set("idle"); commands.incrementAndGet(); }
            byte[] body = ("{\"instanceId\":\"" + instance + "\",\"protocolVersion\":1,\"capabilities\":[\"requestFilter\",\"continuousRecording\"],\"state\":\"" + state.get() + "\",\"lastRecording\":\"" + lastRecording.get() + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        }); server.start();
        Properties data = new Properties(); data.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
        data.setProperty("port", Integer.toString(server.getAddress().getPort())); data.setProperty("name", name);
        data.setProperty("instance", instance); data.setProperty("module", name.toLowerCase());
        try (var out = Files.newOutputStream(Files.createDirectories(root.resolve(".agents")).resolve(instance + ".properties"))) { data.store(out, "fixture"); }
        return lastRecording;
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < until) {
            AtomicBoolean ready = new AtomicBoolean(); SwingUtilities.invokeAndWait(() -> ready.set(condition.getAsBoolean()));
            if (ready.get()) return; Thread.sleep(20);
        }
        fail("Service UI did not publish the expected state");
    }
    private static void layout(Container parent) { parent.doLayout(); for (Component child : parent.getComponents()) if (child instanceof Container container) layout(container); }
    private static <T> T find(Container parent, Class<T> type, String text) {
        for (Component child : parent.getComponents()) {
            if (type.isInstance(child) && (text == null || child instanceof JButton button && text.equals(button.getText()))) return type.cast(child);
            if (child instanceof Container container) { T found = find(container, type, text); if (found != null) return found; }
        }
        return null;
    }
}
