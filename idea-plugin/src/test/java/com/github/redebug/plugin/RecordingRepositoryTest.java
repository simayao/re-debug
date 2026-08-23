package com.github.redebug.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class RecordingRepositoryTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void loadsV2CallsAndFramesByStableIds() throws Exception {
        Path recording = temporary.newFolder("recording").toPath();
        Files.write(recording.resolve("recording.json"), Arrays.asList("{\"schemaVersion\":2}"), StandardCharsets.UTF_8);
        Files.write(recording.resolve("calls.jsonl"), Arrays.asList(
            "{\"kind\":\"CALL_START\",\"callId\":10,\"parentCallId\":0,\"className\":\"a.Controller\",\"methodName\":\"get\",\"descriptor\":\"()V\",\"threadName\":\"http\"}",
            "{\"kind\":\"CALL_START\",\"callId\":20,\"parentCallId\":10,\"className\":\"a.Service\",\"methodName\":\"load\",\"descriptor\":\"(I)V\",\"threadName\":\"worker\"}",
            "{\"kind\":\"CALL_END\",\"callId\":20,\"durationNanos\":1000}"), StandardCharsets.UTF_8);
        Files.write(recording.resolve("snapshots.jsonl"), Arrays.asList(
            "{\"snapshotId\":30,\"callId\":20,\"line\":42,\"offsetNanos\":500,\"stack\":[10,20],\"variables\":[{\"name\":\"id\",\"value\":7}]}"), StandardCharsets.UTF_8);

        RequestTrace trace = new RecordingRepository().open(recording);

        assertEquals(2, trace.schemaVersion);
        assertEquals(Arrays.asList(20L), trace.calls.get(10L).children);
        assertEquals(42, trace.frames.get(20L).get(0).line);
        assertTrue(trace.frames.get(20L).get(0).variables.get(0).toString().contains("id = 7"));
    }
}
