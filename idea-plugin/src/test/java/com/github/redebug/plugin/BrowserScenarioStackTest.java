package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BrowserScenarioStackTest {
    @Test public void formatsOldFramesAndNamedAsyncFrames() {
        var row = JsonParser.parseString("""
            {"type":"request","stack":[
                {"url":"http://localhost/Query.vue","line":0,"column":8},
                {"functionName":"loadOrders","url":"http://localhost/orders.js","line":11,"column":null,"async":true}
            ]}
            """).getAsJsonObject();
        String stack = BrowserScenarioPanel.formatStack(row);
        assertTrue(stack.contains("http://localhost/Query.vue:1:9"));
        assertTrue(stack.contains("async loadOrders  (http://localhost/orders.js:12)"));
        assertFalse(stack.contains("orders.js:12:"));
    }
}
