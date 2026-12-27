package com.github.redebug.plugin;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class RecordingManifestIndexTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final RecordingManifestIndex index = new RecordingManifestIndex();
    private final AtomicInteger reads = new AtomicInteger();

    private Path manifest(Path root, String directory, String id) throws Exception {
        Path dir = Files.createDirectories(root.resolve(directory));
        Files.writeString(dir.resolve("recording.json"),
            "{\"id\":\""+id+"\",\"request\":{\"method\":\"GET\",\"url\":\"/demo\"}}");
        return dir;
    }

    private Map<String,Path> lookup(Path root) throws Exception {
        return index.unique(root, Set.of("a","b"), file -> {
            reads.incrementAndGet();
            return Files.readString(file);
        });
    }

    @Test public void refreshReusesStableFilesAndRejectsEveryDuplicate() throws Exception {
        Path root = temp.getRoot().toPath();
        Path first = manifest(root,"one","a");
        assertEquals(Map.of("a",first), lookup(root));
        assertEquals(Map.of("a",first), lookup(root));
        assertEquals(1, reads.get());
        Path second = manifest(root,"two","a");
        Path third = manifest(root,"three","a");
        assertTrue(lookup(root).isEmpty());
        assertEquals(3, reads.get());
        Files.delete(third.resolve("recording.json"));
        Path file = second.resolve("recording.json");
        Path replacement = manifest(root,".pending","b").resolve("recording.json");
        Files.setLastModifiedTime(replacement, Files.getLastModifiedTime(file));
        Files.move(replacement,file,StandardCopyOption.REPLACE_EXISTING);
        assertEquals(Map.of("a",first,"b",second),lookup(root));
        assertEquals(4, reads.get());
        assertTrue(lookup(temp.newFolder().toPath()).isEmpty());
    }

    @Test public void ignoresHiddenAndLinkedEntriesAndRetriesBrokenManifests() throws Exception {
        Path root = temp.getRoot().toPath();
        Path valid = manifest(root,"valid","a");
        Path hidden = manifest(root,".hidden","a");
        Files.createSymbolicLink(root.resolve("linked"),valid);
        Files.createSymbolicLink(temp.newFolder("alias").toPath().resolve("recording.json"),hidden.resolve("recording.json"));
        Path broken = temp.newFolder("broken").toPath();
        Files.writeString(broken.resolve("recording.json"),"{");
        assertEquals(Map.of("a",valid), lookup(root));
        manifest(root,"broken","b");
        assertEquals(Map.of("a",valid,"b",broken),lookup(root));
    }

    @Test public void streamsLargeCallFileAndProjectsOnlyCallStarts() throws Exception {
        Path root = temp.getRoot().toPath();
        Path dir = manifest(root,"one","a");
        Path scenarios = temp.newFolder(".browser-scenarios").toPath();
        String id = UUID.randomUUID().toString();
        Files.writeString(scenarios.resolve(id+".json"), """
            {"id":"%s","events":[{"type":"request","recordingId":"a","method":"GET","url":"/demo","at":1}]}
            """.formatted(id));
        Path calls = dir.resolve("calls.jsonl");
        try (var writer = Files.newBufferedWriter(calls)) {
            String end = "{\"kind\":\"CALL_END\",\"padding\":\""+"x".repeat(8192)+"\"}\n";
            for (int i=0; i<2048; i++) writer.write(end);
            writer.write("{\"kind\":\"CALL_START\",\"callId\":1,\"secret\":\"private\"}");
        }
        assertTrue(Files.size(calls) > (16L << 20));
        var result = new ScenarioChain(index).load(scenarios,id);
        var request = result.getAsJsonArray("requests").get(0).getAsJsonObject();
        assertEquals("[{\"callId\":1}]",request.getAsJsonObject("backend").getAsJsonArray("calls").toString());
        assertFalse(result.toString().contains("private"));
        try (var file = new java.io.RandomAccessFile(calls.toFile(),"rw")) { file.setLength(64L << 20); }
        assertThrows(java.io.IOException.class, () -> new ScenarioChain(index).load(scenarios,id));
    }
}
