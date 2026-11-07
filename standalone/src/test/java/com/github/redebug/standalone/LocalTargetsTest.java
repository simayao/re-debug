package com.github.redebug.standalone;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LocalTargetsTest {
    @TempDir Path root;
    @Test void findsLiveRegisteredTargetAndIgnoresInvalidEntries() throws Exception {
        Path registry = Files.createDirectories(root.resolve(".agents"));
        Files.writeString(registry.resolve("active.properties"), "pid=" + ProcessHandle.current().pid() + "\nport=12345\ninstance=abc\nname=orders\n");
        Files.writeString(registry.resolve("bad.properties"), "pid=invalid\nport=3\ninstance=x\n");
        var targets = LocalTargets.discover(root);
        assertEquals(1, targets.size());
        assertEquals("orders", targets.get(0).name());
        assertEquals("abc", targets.get(0).instance());
        assertEquals(12345, targets.get(0).port());
    }
}
