package com.github.redebug.plugin;

import com.google.gson.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChainViewerTest {
    @Test public void linksSelectionAndRejectsAnotherScenario() {
        var report = JsonParser.parseString("""
            {"scenarioId":"s","clicks":[{"at":1,"actionId":"a"}],"changes":[],
            "requests":[{"at":2,"networkEventId":"r","precedingAction":"a","backend":{"calls":[
            {"callId":1,"parentCallId":0},{"callId":2,"parentCallId":1}]}}]}
            """).getAsJsonObject();
        var request = report.getAsJsonArray("requests").get(0).getAsJsonObject();
        var v = ChainViewer.build(report,"s",request);
        assertEquals(v.root().getChildAt(0),v.focus().getParent());
        assertEquals(1,v.focus().getChildAt(0).getChildAt(0).getChildCount());
        assertThrows(IllegalArgumentException.class,()->ChainViewer.build(report,"other",request));
    }

    @Test public void navigationRequiresUniqueEventAndSameRecording() {
        var link = new ChainViewer.Link("n","r",10,100);
        var event = JsonParser.parseString("""
            {"type":"request","networkEventId":"n","recordingId":"r"}
            """).getAsJsonObject();
        ChainViewer.locate(link,true,java.util.List.of(event,event),(i,b,c,q) -> fail());
        event.addProperty("recordingId","other");
        ChainViewer.locate(link,true,java.util.List.of(event),(i,b,c,q) -> fail());
    }

}
