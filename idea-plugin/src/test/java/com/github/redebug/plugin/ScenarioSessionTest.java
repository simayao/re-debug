package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScenarioSessionTest {
    @Test public void switchingDirectoryRejectsOldCompletionsAndResetsRevision() {
        var session = new ScenarioSession();
        var a = java.nio.file.Path.of("a");
        session.bind(a);
        var old = session.binding();
        var snapshot = new JsonObject();
        snapshot.addProperty("id", java.util.UUID.randomUUID().toString());
        snapshot.addProperty("revision", 9);
        assertTrue(session.received(old, snapshot));
        assertFalse(session.bind(a.resolve(".")));
        assertTrue(session.bind(a.resolveSibling("b")));
        assertNotEquals(old.id(), session.binding().id());
        assertFalse(session.received(old, snapshot));
        assertEquals("", session.latest().get("scenarioId").getAsString());
        snapshot.addProperty("revision", 1);
        assertTrue(session.received(session.binding(), snapshot));
        assertEquals(1, session.latest().get("revision").getAsLong());
    }

    @Test public void navigationUsesFirstControllerLineUnlessRootRequested() {
        var root = new CallNode(1, 0, "AccessLogInterceptor", "preHandle", "", "");
        var handler = new CallNode(57, 0, "A3CaptchaController", "generateIMageCode", "", "");
        var frame = new FrameSnapshot(59, 57, 33, 1, java.util.List.of(), java.util.List.of());
        var calls = new java.util.LinkedHashMap<Long, CallNode>();
        calls.put(1L, root);
        calls.put(57L, handler);
        var trace = new RequestTrace(null, 2, calls, java.util.Map.of(57L, java.util.List.of(frame)));
        assertSame(frame, ScenarioNavigator.target(trace, false).frame());
        assertSame(root, ScenarioNavigator.target(trace, true).call());
        assertSame(root, ScenarioNavigator.target(new RequestTrace(null, 2, calls, java.util.Map.of()), false).call());
    }

    @Test public void latestStateIsIsolatedAndIdempotent() {
        var a = new ScenarioSession();
        var b = new ScenarioSession();
        var snapshot = new JsonObject();
        String id = java.util.UUID.randomUUID().toString();
        snapshot.addProperty("id", id);
        snapshot.addProperty("selectedRequest", id);
        snapshot.addProperty("revision", 2);
        snapshot.addProperty("secret", "private");
        a.received(snapshot);
        snapshot.addProperty("revision", 1);
        snapshot.remove("selectedRequest");
        a.received(snapshot);
        assertEquals(1, a.latest().get("sequence").getAsInt());
        assertEquals(id, a.latest().get("selectedRequest").getAsString());
        assertFalse(a.latest().has("secret"));
        assertEquals(0, b.latest().get("sequence").getAsInt());
        assertNotEquals(a.latest().get("sessionId"), b.latest().get("sessionId"));
    }
}
