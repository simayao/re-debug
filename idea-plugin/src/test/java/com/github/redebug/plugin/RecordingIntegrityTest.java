package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import static org.junit.Assert.*;

public class RecordingIntegrityTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path recording(String manifest) throws Exception {
        Path p = temporary.newFolder().toPath(); Files.writeString(p.resolve("recording.json"), manifest); return p;
    }
    @Test public void rejectsUnknownOrInvalidManifestVersions() throws Exception {
        for (String manifest : List.of("{\"schemaVersion\":3}", "{\"schemaVersion\":2.5}", "{\"schemaVersion\":\"2\"}", "{}", "not json")) {
            Path p = recording(manifest);
            assertThrows(IOException.class, () -> new RecordingRepository().open(p));
        }
    }
    @Test public void recoversUsableDataAndReportsCorruptionReferencesAndTruncation() throws Exception {
        Path p = recording("{\"schemaVersion\":2,\"truncated\":true,\"truncationReason\":\"maxEvents\"}");
        Files.write(p.resolve("calls.jsonl"), List.of(
            "{\"kind\":\"CALL_START\",\"callId\":1,\"parentCallId\":99,\"threadId\":21}",
            "{\"kind\":\"CALL_START\",\"callId\":1}", "bad json"));
        Files.write(p.resolve("snapshots.jsonl"), List.of(
            "{\"snapshotId\":2,\"callId\":1,\"line\":30,\"stack\":[99,1]}",
            "{\"snapshotId\":2,\"callId\":1}",
            "{\"snapshotId\":3,\"callId\":88}"));
        RequestTrace trace = new RecordingRepository().open(p);
        assertEquals(1, trace.calls.size()); assertEquals(2, new HistoryIndex(trace).all.size());
        String diagnostics = String.join("\n", trace.diagnostics);
        for (String text : List.of("maxEvents", "Duplicate call", "Duplicate snapshot", "corrupt row", "missing stack", "missing call", "Missing parent")) {
            assertTrue(diagnostics, diagnostics.contains(text));
        }
    }
    @Test public void breaksCyclesForGraphAndRetainsAncestryWarning() throws Exception {
        Path p = recording("{\"schemaVersion\":2}");
        Files.write(p.resolve("calls.jsonl"), List.of(
            "{\"kind\":\"CALL_START\",\"callId\":1,\"parentCallId\":3}",
            "{\"kind\":\"CALL_START\",\"callId\":3,\"parentCallId\":1}"));
        RequestTrace trace = new RecordingRepository().open(p);
        assertEquals(1, trace.roots().size());
        assertTrue(trace.diagnostics.stream().anyMatch(text -> text.contains("Cyclic")));
        CallGraphCanvas graph = new CallGraphCanvas(); graph.setTrace(trace);
    }
    @Test public void legacyRecordingsKeepCallsWithoutInventingFrames() throws Exception {
        Path p = temporary.newFolder().toPath();
        Files.write(p.resolve("trace.jsonl"), List.of("{\"kind\":\"ENTER\",\"threadId\":7,\"className\":\"A\",\"methodName\":\"m\"}"));
        RequestTrace trace = new RecordingRepository().open(p);
        assertEquals(1, trace.schemaVersion); assertTrue(trace.frames.isEmpty()); assertEquals(1, trace.calls.size());
        assertTrue(trace.diagnostics.get(0).contains("no recorded line snapshots"));
    }
    @Test public void storesEventBoundsAndThreadIdentity() throws Exception {
        Path p = recording("{\"schemaVersion\":2}");
        Files.write(p.resolve("calls.jsonl"), List.of(
            "{\"kind\":\"CALL_START\",\"sequence\":10,\"callId\":10,\"threadId\":22}",
            "{\"kind\":\"CALL_END\",\"sequence\":19,\"callId\":10}"));
        CallNode call = new RecordingRepository().open(p).calls.get(10L);
        assertEquals(10, call.startSequence); assertEquals(19, call.endSequence); assertEquals(22, call.threadId);
    }
}
