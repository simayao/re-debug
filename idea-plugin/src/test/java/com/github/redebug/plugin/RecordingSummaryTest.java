package com.github.redebug.plugin;

import org.junit.Test;
import java.nio.file.*;
import static org.junit.Assert.*;

public class RecordingSummaryTest {
    @Test public void serviceIdentityIsSearchableAndMissingIdentityRemainsReadable() throws Exception {
        Path root = Files.createTempDirectory("redebug-summary");
        try {
            Files.writeString(root.resolve("recording.json"), "{\"service\":{\"name\":\"Orders\",\"module\":\"orders-module\",\"mainClass\":\"OrdersApplication\",\"processId\":\"1234\",\"instanceId\":\"instance\"}}");
            RecordingSummary summary = RecordingSummary.load(root);
            assertEquals("Orders", summary.serviceName()); assertTrue(summary.toString().contains("orders-module"));
            assertTrue(summary.toString().contains("OrdersApplication")); assertTrue(summary.toString().contains("1234"));
            Files.writeString(root.resolve("recording.json"), "{\"schemaVersion\":2}");
            assertEquals("Unknown service", RecordingSummary.load(root).serviceName());
        } finally { Files.deleteIfExists(root.resolve("recording.json")); Files.deleteIfExists(root); }
    }
}
