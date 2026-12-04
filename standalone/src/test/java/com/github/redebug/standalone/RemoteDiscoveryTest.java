package com.github.redebug.standalone;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class RemoteDiscoveryTest {
    @TempDir Path root;
    @Test void scriptFindsLiveRegistrationsAndIgnoresMalformedAndStaleFiles() throws Exception {
        Path registry = Files.createDirectory(root.resolve(".agents"));
        Files.writeString(registry.resolve("live.properties"), "pid=" + ProcessHandle.current().pid() + "\nport=24567\ninstance=agent-1\nname=private-token\n");
        Files.writeString(registry.resolve("bad.properties"), "pid=bad\nport=22\ninstance=x\n");
        Files.writeString(registry.resolve("stale.properties"), "pid=999999999\nport=22\ninstance=x\n");
        String encoded = Base64.getUrlEncoder().encodeToString(root.toString().getBytes(StandardCharsets.UTF_8));
        Process process = new ProcessBuilder("python3", "-", encoded).start();
        var agents = RemoteDiscovery.execute(process);
        assertEquals(1, agents.size()); assertEquals(24567, agents.get(0).port());
        assertEquals("agent-1", agents.get(0).instance()); assertFalse(agents.get(0).toString().contains("private-token"));
    }
    @Test void rejectsUnsafeHostBeforeLaunching() {
        assertThrows(IllegalArgumentException.class, () -> RemoteDiscovery.discover("host;cmd", 22, "/tmp"));
        assertThrows(IllegalArgumentException.class, () -> RemoteDiscovery.discover("host", 22, ""));
    }
}
