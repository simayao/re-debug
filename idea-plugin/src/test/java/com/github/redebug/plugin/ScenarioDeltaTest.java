package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScenarioDeltaTest {
    @Test public void retriesGapsAndCorrections() {
        var before = JsonParser.parseString("""
            {"id":"a","revision":1,"events":[1,2]}
            """).getAsJsonObject();
        var update = JsonParser.parseString("""
            {"id":"a","revision":3,"baseRevision":1,"prefix":1,"events":[3,4]}
            """).getAsJsonObject();
        var after = ScenarioDelta.apply(before, update);
        assertEquals("[1,3,4]", after.get("events").toString());
        assertFalse(after.has("prefix"));
        assertSame(after, ScenarioDelta.apply(after, update));
        update.addProperty("baseRevision", 2);
        assertNull(ScenarioDelta.apply(before,update));
        assertNull(ScenarioDelta.apply(null,update));
    }

    @org.junit.Rule public org.junit.rules.TemporaryFolder tmp = new org.junit.rules.TemporaryFolder();

    @Test public void commitAndPublishOnlyCompleteSnapshots() throws Exception {
        var root = tmp.getRoot().toPath();
        var session = new ScenarioSession();
        var id = java.util.UUID.randomUUID().toString();
        var request = java.util.UUID.randomUUID().toString();
        var first = """
            {"id":"%s","revision":1,"version":1,"events":[{"type":"navigation","at":1}]}
            """.formatted(id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var second = """
            {"id":"%s","revision":2,"version":1,"baseRevision":1,"prefix":1,"selectedRequest":"%s",
             "events":[{"type":"request","at":2,"networkEventId":"%s"}]}
            """.formatted(id,request,request).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(409, BrowserScenarioReceiver.store(root,second,session::received));
        assertEquals(204, BrowserScenarioReceiver.store(root,first,session::received));
        assertEquals(204, BrowserScenarioReceiver.store(root,second,session::received));
        assertEquals(204, BrowserScenarioReceiver.store(root,second,session::received));
        assertEquals(204, BrowserScenarioReceiver.store(root,first,session::received));
        assertEquals(2, session.latest().get("sequence").getAsInt());
        assertEquals(request, session.latest().get("selectedRequest").getAsString());
        var saved = JsonParser.parseString(java.nio.file.Files.readString(root.resolve(id + ".json"))).getAsJsonObject();
        assertEquals(2, saved.getAsJsonArray("events").size());
        assertFalse(saved.has("baseRevision"));
        assertEquals(1, new ScenarioIndex().latest(root,10).get(0).get("requests").getAsInt());
    }
}
