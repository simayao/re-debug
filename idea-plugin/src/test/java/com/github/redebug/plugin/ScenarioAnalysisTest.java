package com.github.redebug.plugin;

import java.nio.file.Files;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ScenarioAnalysisTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void groupsWithoutExposingRawSql() throws Exception {
        var folder = tmp.getRoot().toPath();
        String row = """
            {"category":"JDBC_EXECUTE","callId":1,"offsetNanos":100,"operation":"execute","sql":"secret"}
            """;
        Files.writeString(folder.resolve("interactions.jsonl"), row + row + "JDBC_EXECUTE broken");
        var result = ScenarioSql.read(folder);
        assertTrue(result.partial());
        assertEquals(2, result.statements().size());
        assertEquals(1, result.statements().get(1).group());
        assertFalse(result.toString().contains("secret"));
    }

    @Test public void excludeAsyncFromSelfTimeCalculation() {
        var a = new CallNode(1,0,"A","main","","t",1,1);
        var b = new CallNode(2,1,"A","sync","","t",1,2);
        var c = new CallNode(3,1,"A","async","","u",2,3);
        a.children.addAll(List.of(2L,3L));
        a.endSequence = 5; b.endSequence = 4;
        a.durationNanos = 10; b.durationNanos = 3; c.durationNanos = 12;
        var trace = new RequestTrace(null,2,Map.of(1L,a,2L,b,3L,c),Map.of());
        assertEquals(7, RecordingAnalysis.selfTime(trace,a).orElseThrow());
        b.endSequence = 0;
        assertTrue(RecordingAnalysis.selfTime(trace,a).isEmpty());
    }

    @Test public void doNotAlignVariablesAcrossSourceVersions() {
        var a = new CallNode(1,0,"A","main","","t",1,1);
        var b = new CallNode(2,0,"A","main","","t",1,1);
        a.sourceHash = "before";
        b.sourceHash = "after";
        var before = new RequestTrace(null,2,Map.of(1L,a),Map.of());
        var after = new RequestTrace(null,2,Map.of(2L,b),Map.of());
        assertEquals("recording.sourceChanged", RecordingAnalysis.firstChange(before,after).message());
        assertEquals(1, RecordingAnalysis.differences(before,after).size());
        assertTrue(RecordingAnalysis.differences(before,before).isEmpty());
    }
}
