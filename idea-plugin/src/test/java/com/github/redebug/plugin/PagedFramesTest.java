package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.util.*;
import java.io.*;
import static org.junit.Assert.*;

public class PagedFramesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path recording(int count) throws Exception {
        Path path = temporary.newFolder().toPath();
        Files.writeString(path.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.writeString(path.resolve("calls.jsonl"), "{\"kind\":\"CALL_START\",\"callId\":1,\"className\":\"app.Service\",\"methodName\":\"run\",\"threadId\":7}\n");
        try (BufferedWriter writer = Files.newBufferedWriter(path.resolve("snapshots.jsonl"))) {
            for (int i = 0; i < count; i++) writer.write("{\"snapshotId\":" + (i + 2) + ",\"callId\":1,\"line\":" + (i % 2 + 10)
                + ",\"offsetNanos\":" + i + ",\"stack\":[1],\"variables\":[{\"name\":\"count\",\"value\":" + i + "}]}\n");
        }
        return path;
    }

    @Test public void navigationIndexDoesNotMaterializeAllFramesAndCachesStayBounded() throws Exception {
        Path path = recording(4000);
        new RecordingRepository().open(path); // Build disk index.
        RequestTrace trace = new RecordingRepository().open(path);
        assertNotNull(trace.pagedFrames);
        HistoryIndex index = new HistoryIndex(trace);
        assertEquals(0, trace.pagedFrames.materializedCount());
        assertEquals(4000, index.all.size()); assertEquals(4000, index.thread(7).size());
        for (int i = 2; i <= 4001; i++) assertEquals(i, index.get(i).snapshotId);
        assertTrue(trace.pagedFrames.materializedCount() <= 512);
        assertTrue(trace.pagedFrames.materializedBytes() <= 8 * 1024 * 1024);
        assertTrue(trace.pagedFrames.encodedPageBytes() <= 8 * 1024 * 1024);
        assertEquals(0, index.get(2).variables.get(0).value.getAsInt());
        assertEquals(3999, index.get(4001).variables.get(0).value.getAsInt());
    }

    @Test public void retainedCursorRemainsSelectableAfterEvictionAndFilteredNavigationWorks() throws Exception {
        RequestTrace trace = new RecordingRepository().open(recording(4000));
        HistorySession session = new HistorySession(new HistoryIndex(trace));
        FrameSnapshot retained = session.cursor();
        for (int i = 2; i <= 4001; i++) session.index.get(i);
        assertNotSame(retained, session.index.get(retained.snapshotId));
        session.last(); session.select(retained);
        assertEquals(2, session.cursor().snapshotId);
        session.filter("Service.run", 11);
        assertEquals(2000, session.visible().size());
        session.first(); assertEquals(3, session.cursor().snapshotId);
        session.move(1); assertEquals(5, session.cursor().snapshotId);
        session.last(); assertEquals(4001, session.cursor().snapshotId);
        session.jump(2); assertEquals(4000, session.visible().size());
        assertTrue(trace.pagedFrames.materializedCount() <= 512);
    }

    @Test public void deletionAfterOpeningDoesNotKeepFileHandlesAndMissingPagesAreExplicit() throws Exception {
        Path path = recording(4000);
        RequestTrace trace = new RecordingRepository().open(path);
        HistoryIndex index = new HistoryIndex(trace);
        Files.delete(path.resolve(".snapshot-index-v1"));
        FrameSnapshot unavailable = index.get(2);
        assertEquals(2, unavailable.snapshotId); assertFalse(unavailable.metadataAvailable);
        assertTrue(unavailable.toString().contains("unavailable"));
        assertTrue(unavailable.variables.get(0).name.contains("unavailable"));
    }

    @Test public void pageChecksumDetectsMetadataChangesAfterOpening() throws Exception {
        Path path = recording(4000);
        RequestTrace trace = new RecordingRepository().open(path);
        try (RandomAccessFile index = new RandomAccessFile(path.resolve(".snapshot-index-v1").toFile(), "rw")) {
            index.seek(40); index.writeLong(999999);
        }
        FrameSnapshot frame = new HistoryIndex(trace).get(2);
        assertEquals(2, frame.snapshotId); assertFalse(frame.metadataAvailable);
        assertTrue(frame.variables.get(0).value.getAsString().contains("changed after opening"));
    }
}
