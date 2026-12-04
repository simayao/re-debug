package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class SnapshotVariablesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void readsUtf8OffsetsCrLfAndFinalLineWithoutNewlineAndBoundsCache() throws Exception {
        Path file = temporary.newFile().toPath();
        StringBuilder data = new StringBuilder();
        List<byte[]> rows = new ArrayList<>(); List<Long> offsets = new ArrayList<>();
        long offset = 0;
        for (int i = 0; i < 100; i++) {
            byte[] row = ("{\"variables\":[{\"name\":\"订单\",\"value\":\"值" + i + "\"}]}").getBytes(StandardCharsets.UTF_8);
            rows.add(row); offsets.add(offset); data.append(new String(row, StandardCharsets.UTF_8));
            if (i != 99) data.append("\r\n"); offset += row.length + 2;
        }
        Files.writeString(file, data);
        SnapshotVariables.Cache cache = new SnapshotVariables.Cache(file);
        for (int i = 0; i < 100; i++) {
            SnapshotVariables values = new SnapshotVariables(cache, offsets.get(i), rows.get(i), 1);
            assertEquals("订单", values.get(0).name); assertEquals("值" + i, values.get(0).value.getAsString());
        }
        assertTrue(cache.size() <= 64);
        assertEquals("值0", new SnapshotVariables(cache, 0, rows.get(0), 1).get(0).value.getAsString());
    }
    @Test public void changedOrMissingRowsRemainExplicitlyUnavailable() throws Exception {
        Path file = temporary.newFile().toPath(); byte[] bytes = "{\"variables\":[{\"name\":\"i\",\"value\":1}]}".getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);
        SnapshotVariables values = new SnapshotVariables(new SnapshotVariables.Cache(file), 0, bytes, 1);
        Files.writeString(file, "{\"variables\":[{\"name\":\"i\",\"value\":9}]}");
        assertTrue(values.get(0).value.getAsString().contains("changed after indexing"));
        Files.delete(file);
        assertTrue(new SnapshotVariables(new SnapshotVariables.Cache(file), 0, bytes, 1).get(0).name.contains("unavailable"));
    }
}
