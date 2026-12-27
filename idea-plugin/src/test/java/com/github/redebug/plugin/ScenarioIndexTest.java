package com.github.redebug.plugin;

import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ScenarioIndexTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    @Test public void sortBeforeLimitAndInvalidate() throws Exception {
        var root = tmp.getRoot().toPath();
        var index = new ScenarioIndex();
        for (int n = 0; n <= 1000; n++)
            Files.writeString(root.resolve(n + ".json"), "{\"startedAt\":" + n + "}");
        var rows = index.latest(root, 1000);
        assertEquals(1000, rows.size());
        assertEquals("1000", rows.get(0).get("id").getAsString());
        assertSame(rows.get(0), index.latest(root, 1).get(0));
        Files.delete(root.resolve("1000.json"));
        Files.writeString(root.resolve("1.json"), "{\"startedAt\":2000}");
        assertEquals("1", index.latest(root, 1).get(0).get("id").getAsString());
    }
}
