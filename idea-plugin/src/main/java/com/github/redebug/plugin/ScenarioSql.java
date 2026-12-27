package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import java.nio.file.*;
import java.util.*;

record ScenarioSql(List<Entry> statements, boolean partial) {
    record Entry(long callId, long offsetNanos, String operation, int group, boolean failed) {
        @Override public String toString() {
            return String.format(Locale.ROOT, "+%.3f ms · JDBC #%d · %s · call %d%s",
                offsetNanos / 1e6, group, operation, callId, failed ? " · failed" : "");
        }
    }

    static ScenarioSql read(Path directory) {
        var rows = new ArrayList<Entry>();
        var groups = new HashMap<String,Integer>();
        if (directory == null) return new ScenarioSql(rows, false);
        Path file = directory.resolve("interactions.jsonl");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return new ScenarioSql(rows, false);
        boolean partial = false;
        try (var input = Files.newBufferedReader(file)) {
            if (Files.size(file) > 32L * 1024 * 1024) return new ScenarioSql(rows, true);
            for (String line; (line = input.readLine()) != null;) {
                if (Thread.currentThread().isInterrupted() || rows.size() >= 1000) return new ScenarioSql(rows, true);
                if (!line.contains("JDBC_EXECUTE")) continue;
                try {
                    var event = JsonParser.parseString(line).getAsJsonObject();
                    if (!"JDBC_EXECUTE".equals(event.get("category").getAsString())) continue;
                    String op = event.get("operation").getAsString();
                    String sql = event.get("sql").getAsString();
                    int group = sql.isBlank() ? 0 : groups.computeIfAbsent(sql, ignored -> groups.size() + 1);
                    rows.add(new Entry(event.get("callId").getAsLong(), event.get("offsetNanos").getAsLong(),
                        Set.of("execute","executeQuery","executeUpdate","executeBatch","executeLargeUpdate").contains(op)
                            ? op : "execute", group, event.has("failure")));
                } catch (RuntimeException invalid) { partial = true; }
            }
        } catch (java.io.IOException unavailable) { partial = true; }
        return new ScenarioSql(List.copyOf(rows), partial);
    }
}
