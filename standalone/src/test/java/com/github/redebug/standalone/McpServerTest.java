package com.github.redebug.standalone;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class McpServerTest {
    @TempDir Path root;
    @Test void controlToolsAreOptInAndMarkedStateChanging() throws Exception {
        McpServer disabled = new McpServer(root, "secret", false);
        disabled.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        var rejected = disabled.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"arm_next_request\",\"arguments\":{}}}");
        assertTrue(rejected.getAsJsonObject("result").get("isError").getAsBoolean());
        McpServer enabled = new McpServer(root, "secret", true);
        enabled.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        var list = enabled.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").getAsJsonObject("result").getAsJsonArray("tools");
        assertEquals(21, list.size());
        for (JsonElement element : list) {
            JsonObject tool = element.getAsJsonObject();
            if (List.of("arm_next_request", "cancel_recording", "install_snapshot_probe", "clear_snapshot_probe").contains(tool.get("name").getAsString()))
                assertFalse(tool.getAsJsonObject("annotations").get("readOnlyHint").getAsBoolean());
        }
    }
    @Test void remoteDiscoveryAndTransferAreExplicitlyEnabled() throws Exception {
        McpServer disabled = new McpServer(root, "secret", false, false);
        disabled.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        String listRequest = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        assertFalse(disabled.handle(listRequest).toString().contains("discover_remote_agents"));
        McpServer enabled = new McpServer(root, "secret", true, true);
        enabled.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        JsonArray tools = enabled.handle(listRequest).getAsJsonObject("result").getAsJsonArray("tools");
        assertTrue(tools.toString().contains("discover_remote_agents"));
        assertTrue(tools.toString().contains("debug_connect_remote"));
        JsonObject download = null;
        for (JsonElement element : tools) if (element.getAsJsonObject().get("name").getAsString().equals("download_remote_recording")) download = element.getAsJsonObject();
        assertNotNull(download); assertFalse(download.getAsJsonObject("annotations").get("readOnlyHint").getAsBoolean());
    }
    @Test void protocolListsAndReadsEvidenceAndRejectsTraversal() throws Exception {
        Path rec = Files.createDirectory(root.resolve("record-1"));
        Files.writeString(rec.resolve("recording.json"), "{\"schemaVersion\":2}");
        Files.write(rec.resolve("calls.jsonl"), List.of("{\"kind\":\"CALL_START\",\"callId\":1,\"className\":\"demo.Service\",\"methodName\":\"run\"}"));
        Files.write(rec.resolve("snapshots.jsonl"), List.of("{\"snapshotId\":4,\"callId\":1,\"line\":12,\"stack\":[1],\"variables\":[{\"name\":\"n\",\"value\":42}]}"));
        String input = String.join("\n", List.of(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"get_snapshot\",\"arguments\":{\"recordingId\":\"record-1\",\"snapshotId\":4}}}",
            "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"get_calls\",\"arguments\":{\"recordingId\":\"../elsewhere\"}}}"));
        StringWriter output = new StringWriter();
        new McpServer(root).serve(new StringReader(input), output);
        String[] lines = output.toString().split("\n");
        assertEquals(4, lines.length);
        JsonObject init = JsonParser.parseString(lines[0]).getAsJsonObject();
        assertEquals("2025-06-18", init.getAsJsonObject("result").get("protocolVersion").getAsString());
        assertEquals(7, JsonParser.parseString(lines[1]).getAsJsonObject().getAsJsonObject("result").getAsJsonArray("tools").size());
        JsonObject result = JsonParser.parseString(lines[2]).getAsJsonObject().getAsJsonObject("result");
        assertFalse(result.get("isError").getAsBoolean());
        JsonObject data = JsonParser.parseString(result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString()).getAsJsonObject();
        assertEquals("42", data.getAsJsonArray("variables").get(0).getAsJsonObject().get("json").getAsString());
        assertTrue(JsonParser.parseString(lines[3]).getAsJsonObject().getAsJsonObject("result").get("isError").getAsBoolean());
    }
}
