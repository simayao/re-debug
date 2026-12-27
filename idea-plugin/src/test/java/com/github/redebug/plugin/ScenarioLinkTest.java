package com.github.redebug.plugin;

import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static com.github.redebug.plugin.RecordingLink.State.*;

public class ScenarioLinkTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private RecordingSummary record(String id, String req) throws Exception {
        var path = tmp.newFolder().toPath();
        Files.writeString(path.resolve("recording.json"), "{\"id\":\"" + id + "\",\"debugRequestId\":\"" + req + "\"}");
        return RecordingSummary.load(path);
    }

    @Test public void reverseCompletionAndConflicts() throws Exception {
        var a = record("a","1");
        var b = record("b","2");
        var rows = List.of(b,a);
        assertEquals(a.directory, RecordingLink.resolve(rows,"a","1").directory());
        assertEquals(b.directory, RecordingLink.resolve(rows,"","2").directory());
        assertEquals(CONFLICT, RecordingLink.resolve(rows,"a","2").state());
        assertEquals(PENDING, RecordingLink.resolve(rows,"c","2").state());
        assertEquals(AMBIGUOUS, RecordingLink.resolve(List.of(a,a),"","1").state());
    }
}
