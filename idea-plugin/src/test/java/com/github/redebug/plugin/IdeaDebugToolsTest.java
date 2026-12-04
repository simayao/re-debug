package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

public final class IdeaDebugToolsTest extends BasePlatformTestCase {
    public void testListsNoLiveSessionAndRejectsUnknownSession() throws Exception {
        IdeaDebugTools tools = new IdeaDebugTools(getProject());
        assertEquals(0, tools.call("idea_debug_sessions", new JsonObject()).getAsJsonArray().size());
        JsonObject args = new JsonObject(); args.addProperty("session", "missing"); args.addProperty("action", "resume");
        try { tools.call("idea_debug_control", args); fail("Unknown session must be rejected"); }
        catch (java.util.concurrent.ExecutionException expected) { assertTrue(expected.getCause().getMessage().contains("Unknown session")); }
    }
    public void testServiceStopsAndRotatesCredentials() throws Exception {
        CodexDebugService service = getProject().getService(CodexDebugService.class);
        try {
            String first = service.start(); assertEquals(first, service.start());
            service.stop(); assertFalse(first.equals(service.start()));
        } finally { service.stop(); }
    }
}
