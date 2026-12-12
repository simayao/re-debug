package com.github.redebug.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public final class LocalApplicationReadinessTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void requiresBothLocalListenerAndMatchingProcessAgent() throws Exception {
        var root = temporary.getRoot().toPath();
        long pid = ProcessHandle.current().pid();
        try (var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var target = URI.create("http://127.0.0.1:" + listener.getLocalPort());
            assertThrows(TimeoutException.class,
                () -> LocalApplicationReadiness.await(pid, root, target, Duration.ofMillis(100)));
            var agents = Files.createDirectory(root.resolve(".agents"));
            Files.writeString(agents.resolve("matching.properties"),
                "pid=" + pid + "\nport=63343\ninstance=matching\n");

            assertEquals("matching", LocalApplicationReadiness.await(pid, root, target, Duration.ofSeconds(1)).instance());
        }
        assertThrows(IllegalArgumentException.class,
            () -> LocalApplicationReadiness.requireLocalHttp(URI.create("https://example.com")));
    }
}
