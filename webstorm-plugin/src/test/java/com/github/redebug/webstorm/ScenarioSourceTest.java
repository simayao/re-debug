package com.github.redebug.webstorm;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ScenarioSourceTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    @Test public void opensRootVueAtRecordedCoordinates() throws Exception {
        var root = tmp.getRoot().toPath().toRealPath();
        var file = Files.writeString(root.resolve("Register.vue"), "test");
        var event = JsonParser.parseString("""
            {"stack":[{"url":"http://localhost/Register.vue","line":3,"column":3}]}
            """).getAsJsonObject();
        assertEquals(List.of(new ScenarioSource(file,3,3)), ScenarioSource.find(root,event));
    }

    @Test public void resolvesBusinessFramesAndKeepsAmbiguity() throws Exception {
        var root = tmp.getRoot().toPath().toRealPath();
        var file = Files.createDirectories(root.resolve("a/src")).resolve("api.ts");
        Files.writeString(file, "test");
        var event = JsonParser.parseString("""
            {"stack":[{"url":"webpack:///src/api.ts","line":2,"column":4},
            {"url":"http://localhost/node_modules/src/api.ts"}]}
            """).getAsJsonObject();
        assertEquals(List.of(new ScenarioSource(file,2,4)), ScenarioSource.find(root,event));
        Files.copy(file, Files.createDirectories(root.resolve("b/src")).resolve("api.ts"));
        assertEquals(2, ScenarioSource.find(root,event).size());
        var outside = JsonParser.parseString("""
            {"components":[{"url":"%2e%2e/src/api.ts"}]}
            """).getAsJsonObject();
        assertTrue(ScenarioSource.find(root,outside).isEmpty());
    }
}
