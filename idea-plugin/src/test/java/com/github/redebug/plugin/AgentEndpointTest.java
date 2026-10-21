package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class AgentEndpointTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void discoversIndependentInstancesAndIgnoresInvalidOrDeadEntries() throws Exception {
        Path root = temporary.newFolder().toPath(), directory = Files.createDirectory(root.resolve(".agents"));
        write(directory.resolve("one.properties"), "one", "Order service", "63343", ProcessHandle.current().pid());
        write(directory.resolve("two.properties"), "two", "Payment service", "63344", ProcessHandle.current().pid());
        write(directory.resolve("dead.properties"), "dead", "dead", "63345", Long.MAX_VALUE);
        write(directory.resolve("invalid.properties"), "invalid", "invalid", "70000", ProcessHandle.current().pid());
        List<AgentEndpoint> endpoints = AgentEndpoint.discover(root);
        assertEquals(2, endpoints.size()); assertEquals("one", endpoints.get(0).instance());
        assertNotEquals(endpoints.get(0).port(), endpoints.get(1).port());
        assertTrue(endpoints.get(1).toString().contains("Payment service"));
    }
    private static void write(Path path, String instance, String name, String port, long pid) throws Exception {
        Properties data = new Properties(); data.setProperty("instance", instance); data.setProperty("name", name);
        data.setProperty("port", port); data.setProperty("pid", Long.toString(pid));
        try (var output = Files.newOutputStream(path)) { data.store(output, "test"); }
    }
}
