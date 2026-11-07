package com.github.redebug.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StandaloneHistoryTest {
    @TempDir Path root;

    @Test void browsesSnapshotsAndFrozenValuesWithoutTargetJvm() throws Exception {
        Files.writeString(root.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.write(root.resolve("calls.jsonl"), List.of(
            "{\"kind\":\"CALL_START\",\"callId\":1,\"parentCallId\":0,\"className\":\"demo.Service\",\"methodName\":\"run\",\"threadId\":5}",
            "{\"kind\":\"CALL_START\",\"callId\":2,\"parentCallId\":1,\"className\":\"demo.Dao\",\"methodName\":\"load\",\"threadId\":5}",
            "{\"kind\":\"CALL_THROW\",\"callId\":2,\"failureMessage\":\"failure\"}"));
        Files.write(root.resolve("snapshots.jsonl"), List.of(
            "{\"snapshotId\":1,\"callId\":1,\"line\":10,\"stack\":[1],\"variables\":[{\"name\":\"count\",\"value\":1}]}",
            "{\"snapshotId\":2,\"callId\":2,\"line\":20,\"stack\":[1,2],\"variables\":[{\"name\":\"count\",\"value\":2}]}"));
        StandaloneHistory history = StandaloneHistory.open(root);
        assertEquals(2, history.calls().size());
        assertTrue(history.calls().get(1).failed());
        assertEquals(2, history.snapshotCount());
        assertEquals(2, history.snapshots(1, 1).get(0).id());
        assertEquals(2, history.position(1, 1).snapshot().id());
        assertEquals(1, history.position(2, -1).snapshot().id());
        assertEquals(0, history.position(1, -1).index());
        assertEquals("demo.Dao", history.sourceReference(2).className());
        assertEquals("2", history.variables(2).get(0).json());
        assertTrue(history.stack(2).containsAll(List.of(1L, 2L)));
        assertThrows(IllegalArgumentException.class, () -> history.variables(99));
        assertThrows(IllegalArgumentException.class, () -> history.snapshots(0, 1001));
    }
}
