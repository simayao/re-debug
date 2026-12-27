package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class RecordingRetentionTest {
    @TempDir Path root;
    private AgentConfig config(String options) {
        return AgentConfig.parse("output64=" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(root.toString().getBytes(StandardCharsets.UTF_8)) + ";" + options);
    }
    private Path recording(String date) throws Exception {
        Path path = Files.createDirectory(root.resolve(date + "-000000-000-abcdef12"));
        Files.write(path.resolve("recording.json"), new byte[10]);
        return path;
    }
    @Test void disabledRetentionKeepsFilesAndCreatesNoLock() throws Exception {
        Path old = recording("20000101"); RecordingRetention.clean(config(""), null);
        assertTrue(Files.exists(old)); assertFalse(Files.exists(root.resolve(".retention.lock")));
    }
    @Test void removesOldestAndProtectsPinsUnknownFilesAndCurrentRecording() throws Exception {
        Path old = recording("20000101"), pinned = recording("20000102"), unknown = recording("20000103"), current = recording("20000104");
        Files.write(pinned.resolve(".pinned"), new byte[0]); Files.write(unknown.resolve("notes.txt"), new byte[0]);
        Path temp = Files.createDirectory(root.resolve(".in-progress.tmp"));
        RecordingRetention.clean(config("retentionCount=1"), current);
        assertFalse(Files.exists(old)); assertTrue(Files.exists(pinned)); assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(current)); assertTrue(Files.exists(temp));
    }
    @Test void backgroundPassProtectsLastPublicationEvenIfItStartedEarlier() throws Exception {
        AgentConfig settings = config("retentionCount=1");
        Path old = recording("20000101");
        Path first = root.resolve("20000103-000000-000-abcdef12");
        Path last = root.resolve("20000102-000000-000-abcdef12");
        for (Path destination : new Path[]{first, last}) {
            Path temp = Files.createTempDirectory(root, ".pending");
            Files.write(temp.resolve("recording.json"), new byte[10]);
            RecordingRetention.publish(settings, temp, destination);
        }
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while ((Files.exists(first) || Files.exists(old)) && System.nanoTime() < deadline) Thread.sleep(10);
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(old));
        assertTrue(Files.isRegularFile(last.resolve("recording.json")));
    }

    @Test void appliesAgeAndByteLimits() throws Exception {
        Path old = recording("20000101"), newer = recording("20000102");
        RecordingRetention.clean(config("retentionBytes=10"), null);
        assertFalse(Files.exists(old)); assertTrue(Files.exists(newer));
        RecordingRetention.clean(config("retentionDays=1"), null);
        assertFalse(Files.exists(newer));
    }
    @Test void neverFollowsRecordingOrPayloadSymlinks() throws Exception {
        Path outside = Files.createTempDirectory("redebug-retention-outside-");
        try {
            Path target = Files.write(outside.resolve("data"), new byte[]{1});
            Path linked = recording("20000101"); Files.createSymbolicLink(linked.resolve("snapshots.jsonl"), target);
            Files.createSymbolicLink(root.resolve("20000102-000000-000-abcdef12"), outside);
            RecordingRetention.clean(config("retentionDays=1"), null);
            assertTrue(Files.exists(linked)); assertTrue(Files.exists(target));
        } finally { Files.deleteIfExists(outside.resolve("data")); Files.deleteIfExists(outside); }
    }
}
