package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.util.UUID;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ScenarioQueriesTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    @Test public void exposeEvidenceWithoutPayload() throws Exception {
        var root = tmp.getRoot().toPath();
        var id = UUID.randomUUID().toString();
        var file = Files.createDirectory(root.resolve(".browser-scenarios")).resolve(id + ".json");
        Files.writeString(file, """
            {"id":"%s","events":[{"type":"navigation","url":"secret"},{"type":"request","url":"secret","recordingId":"abc"}]}
            """.formatted(id));
        var dir = Files.createDirectory(root.resolve("record1"));
        Files.writeString(dir.resolve("recording.json"), "{\"id\":\"abc\"}");
        var query = new ScenarioQueries();
        var args = new JsonObject();
        args.addProperty("scenario", id);
        assertFalse(query.query(root, "redebug_scenario_list", args).toString().contains("secret"));
        String trace = query.query(root, "redebug_fullstack_trace", args).toString();
        assertTrue(trace.contains("record1"));
        assertFalse(trace.contains("secret"));
        args.addProperty("scenario","../invalid");
        assertThrows(IllegalArgumentException.class, () -> query.query(root,"redebug_fullstack_trace",args));
    }
}
