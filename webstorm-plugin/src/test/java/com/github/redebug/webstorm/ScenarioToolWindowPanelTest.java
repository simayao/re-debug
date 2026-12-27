package com.github.redebug.webstorm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ScenarioToolWindowPanelTest {
    @Test public void sameScenarioRecountsOnlyRequests() {
        var summary = new JsonObject();
        summary.addProperty("requests", 0);
        ScenarioToolWindowPanel.updateSummary(summary, java.util.List.of(event("request"), event("click"), event("request")));
        assertEquals(2, summary.get("requests").getAsInt());
        ScenarioToolWindowPanel.updateSummary(summary, java.util.List.of(event("navigation")));
        assertEquals(0, summary.get("requests").getAsInt());
    }

    @Test
    public void formatsRequestStacksAndSkipsOtherEvents() {
        JsonObject request = event("request");
        assertTrue(ScenarioToolWindowPanel.formatStack(request).contains("submitOrder"));
        assertTrue(ScenarioToolWindowPanel.formatStack(request).contains("orders.js:12:5"));
        assertEquals("", ScenarioToolWindowPanel.formatStack(event("click")));
        JsonObject noStack = event("request");
        noStack.remove("stack");
        assertTrue(ScenarioToolWindowPanel.formatStack(noStack).contains("No JavaScript stack"));
    }

    @Test
    public void parsesAndRejectsConnectionStrings() {
        ScenarioClient.parse("63343:" + "a".repeat(64));
        for (String invalid : new String[]{"", "abc", "63343", ":-token", "99999999:" + "a".repeat(64),
            "63343:" + "z".repeat(64)}) {
            try {
                ScenarioClient.parse(invalid);
                throw new AssertionError("Expected rejection: " + invalid);
            } catch (RuntimeException expected) { /* invalid connection strings must not build a client */ }
        }
    }

    @Test public void onlyExplicitEditorSuccessCounts() {
        var result = new JsonObject();
        assertTrue(!ScenarioToolWindowPanel.opened(result));
        result.addProperty("opened", false);
        assertTrue(!ScenarioToolWindowPanel.opened(result));
        result.addProperty("opened", true);
        assertTrue(ScenarioToolWindowPanel.opened(result));
        result.addProperty("error", "failed");
        assertTrue(!ScenarioToolWindowPanel.opened(result));
    }

    private static JsonObject event(String type) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        JsonObject frame = new JsonObject();
        frame.addProperty("functionName", "submitOrder");
        frame.addProperty("url", "http://localhost:5173/src/orders.js");
        frame.addProperty("line", 11);
        frame.addProperty("column", 4);
        JsonArray stack = new JsonArray();
        stack.add(frame);
        event.add("stack", stack);
        return event;
    }
}
