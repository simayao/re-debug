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

    @Test public void findsExactDebugRequestAndReadsItsSnapshot() throws Exception {
        Path root = temporary.getRoot().toPath();
        String requestId = "a442d98b-1ddb-4ee2-a887-52786a41f999";
        for (String id : Arrays.asList("older", "newer")) {
            Path recording = Files.createDirectory(root.resolve(id));
            Files.writeString(recording.resolve("recording.json"),
                "{\"schemaVersion\":2,\"request\":{\"method\":\"GET\",\"url\":\"http://localhost/orders?secret=hidden\"},"
                    + "\"debugRequestId\":\"" + (id.equals("older") ? requestId : "different") + "\"}");
            Files.writeString(recording.resolve("calls.jsonl"),
                "{\"kind\":\"CALL_START\",\"callId\":1,\"className\":\"demo.OrderService\",\"methodName\":\"load\"}\n");
            Files.writeString(recording.resolve("snapshots.jsonl"),
                "{\"snapshotId\":2,\"callId\":1,\"line\":42,\"stack\":[1],\"variables\":[{\"name\":\"id\",\"value\":7}]}\n");
        }
        var tools = new IdeaRecordingTools();
        var args = new com.google.gson.JsonObject();
        args.addProperty("requestId", requestId);
        var matches = tools.call(root, "idea_recording_list", args).getAsJsonArray();
        assertEquals(1, matches.size());
        var match = matches.get(0).getAsJsonObject();
        assertEquals("older", match.get("recording").getAsString());
        assertEquals("/orders", match.get("path").getAsString());

        args = new com.google.gson.JsonObject();
        args.addProperty("recording", "older");
        args.addProperty("snapshot", "2");
        var snapshot = tools.call(root, "idea_recording_snapshot", args).getAsJsonObject();
        assertEquals(42, snapshot.get("line").getAsInt());
        assertEquals("id = 7", snapshot.getAsJsonArray("variablePreviews").get(0).getAsString());
    }
}
