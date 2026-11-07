package com.github.redebug.plugin;

import org.junit.Test;
import java.nio.file.*;
import java.util.Comparator;
import static org.junit.Assert.*;

public class RecordingSummaryCacheTest {
    @Test public void reusesUnchangedSummariesAndInvalidatesChangedFilesAndPins() throws Exception {
        Path root = Files.createTempDirectory("summary-cache");
        try {
            Path recording = Files.createDirectory(root.resolve("one"));
            Path metadata = recording.resolve("metadata.properties");
            Files.writeString(metadata, "request.method=GET\n");
            RecordingSummaryCache cache = new RecordingSummaryCache();
            RecordingSummary first = cache.load(root).get(0);
            assertSame(first, cache.load(root).get(0));
            Files.writeString(metadata, "request.method=POST\n");
            RecordingSummary changed = cache.load(root).get(0);
            assertNotSame(first, changed); assertEquals("POST", changed.method());
            Files.createFile(recording.resolve(".pinned"));
            assertTrue(cache.load(root).get(0).pinned);
            Files.delete(recording.resolve(".pinned"));
            assertFalse(cache.load(root).get(0).pinned);
            Files.writeString(recording.resolve("recording.json"), "broken json");
            var failed = cache.scan(root);
            assertTrue(failed.recordings().isEmpty());
            assertEquals(1, failed.failures().size());
            assertEquals(recording, failed.failures().get(0).directory());
            assertFalse(failed.failures().get(0).reason().isBlank());
            Files.writeString(recording.resolve("recording.json"), "{}");
            assertTrue(cache.scan(root).failures().isEmpty());
            assertEquals(1, cache.load(root).size());
            Files.delete(metadata); Files.delete(recording.resolve("recording.json")); Files.delete(recording);
            assertTrue(cache.load(root).isEmpty());
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
    @Test public void interruptedRefreshDoesNotPublishResults() throws Exception {
        Thread.currentThread().interrupt();
        try {
            new RecordingSummaryCache().load(Path.of("missing-cache-test-directory"));
            fail("Expected cancellation");
        } catch (java.io.InterruptedIOException expected) {
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }
}
