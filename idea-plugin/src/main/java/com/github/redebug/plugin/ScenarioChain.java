package com.github.redebug.plugin;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Builds a display-only projection from local recordings. Never forward raw row images or SQL. */
final class ScenarioChain {
    private static final Pattern WRITE = Pattern.compile("(?i)^\\s*(insert\\s+into|update|delete\\s+from)\\s+[\"`]?(\\w+)[\"`]?(?=\\s|\\()");
    private final RecordingManifestIndex manifests;

    ScenarioChain() { this(new RecordingManifestIndex()); }
    ScenarioChain(RecordingManifestIndex manifests) { this.manifests = manifests; }

    private long remaining = 64L << 20;

    private void charge(Path file, long limit) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Missing recording");
        long bytes = Files.size(file);
        if (bytes > limit || (remaining -= bytes) < 0) throw new IOException("Recording too large");
    }

    private String read(Path file) throws IOException {
        charge(file, 16L << 20);
        return Files.readString(file);
    }

    private void rows(Path file, java.util.function.Consumer<JsonObject> accept) throws IOException {
        charge(file, 64L << 20);
        try (var reader = Files.newBufferedReader(file)) {
            for (String line; (line = reader.readLine()) != null;) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Load cancelled");
                if (!line.isBlank()) accept.accept(parse(line));
            }
        }
    }
    private static JsonObject parse(String line) { return JsonParser.parseString(line).getAsJsonObject(); }
    private static String s(JsonObject o,String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }
    private static JsonObject copy(JsonObject o, String... keys) {
        var out = new JsonObject();
        for (String key : keys) if (o.has(key) && o.get(key).isJsonPrimitive()) out.add(key,o.get(key));
        return out;
    }
    private static String path(JsonObject o) {
        String url = s(o,"url");
        if (url.startsWith("data:") || url.startsWith("blob:")) return "[resource]";
        return url.split("[?#]",2)[0].replaceFirst("^https?://[^/]+","");
    }
    JsonObject load(Path directory,String id) throws IOException {
        if (!id.matches(ScenarioGateway.ID) || Files.isSymbolicLink(directory)) throw new IOException();
        var scenario = parse(read(directory.resolve(id + ".json")));
        if (!id.equals(s(scenario,"id"))) throw new IOException();
        var events = new ArrayList<JsonObject>();
        var counts = new HashMap<String,Integer>();
        for (var element : scenario.getAsJsonArray("events")) {
            var e = element.getAsJsonObject();
            events.add(e);
            if ("request".equals(s(e,"type"))) counts.merge(s(e,"recordingId"),1,Integer::sum);
        }
        counts.remove("");
        events.sort(Comparator.comparingLong(e -> e.get("at").getAsLong()));
        var root = directory.getParent();
        counts.values().removeIf(count -> count != 1);
        var dirs = manifests.unique(root, counts.keySet(), this::read);
        var out = new JsonObject();
        var requests = new JsonArray();
        var clicks = new JsonArray();
        var changes = new JsonArray();
        out.addProperty("scenarioId",id);
        out.add("requests",requests);
        out.add("clicks",clicks);
        out.add("changes",changes);
        JsonObject click = null;
        for (var e : events) {
            String type = s(e,"type");
            if ("click".equals(type)) {
                click = copy(e,"at","role","actionId","pageId");
                var components = new JsonArray();
                if (e.has("components") && e.get("components").isJsonArray()) for (var item : e.getAsJsonArray("components")) {
                    String component = path(item.getAsJsonObject());
                    components.add(component.substring(component.lastIndexOf('/')+1));
                }
                click.add("components",components);
                clicks.add(click);
            }
            if (!"request".equals(type)) continue;
            String rid = s(e,"recordingId");
            var r = copy(e,"at","networkEventId","method","status","duration","recordingId");
            r.addProperty("url",path(e));
            requests.add(r);
            if (click != null && s(click,"pageId").equals(s(e,"pageId")) &&
                e.get("at").getAsLong()-click.get("at").getAsLong() <= 10000) r.add("precedingAction",click.get("actionId"));
            var stack = new JsonArray();
            if (e.has("stack") && e.get("stack").isJsonArray()) for (var item : e.getAsJsonArray("stack")) {
                var f = item.getAsJsonObject();
                var frame = copy(f,"functionName","line","column");
                String url = path(f);
                frame.addProperty("file",url.substring(url.lastIndexOf('/')+1));
                stack.add(frame);
            }
            r.add("stack",stack);
            var d = dirs.get(rid);
            if (d == null || !Files.isDirectory(d, NOFOLLOW_LINKS)) continue;
            var meta = parse(read(d.resolve("recording.json")));
            var req = meta.getAsJsonObject("request");
            if (!rid.equals(s(meta,"id")) || !path(e).equals(path(req)) || !s(e,"method").equals(s(req,"method"))) continue;
            var backend = copy(meta,"id","truncated");
            var calls = new JsonArray();
            if (Files.exists(d.resolve("calls.jsonl"))) rows(d.resolve("calls.jsonl"), c -> {
                if ("CALL_START".equals(s(c,"kind"))) calls.add(copy(c,"callId","parentCallId","className","methodName"));
            });
            backend.add("calls",calls);
            addWrites(d, backend);
            r.add("backend",backend);
        }
        out.addProperty("state","未核验数据库");
        return out;
    }

    private void addWrites(Path dir, JsonObject backend) throws IOException {
        var writes = new JsonArray();
        backend.add("writes",writes);
        if (Files.exists(dir.resolve("interactions.jsonl"))) {
            rows(dir.resolve("interactions.jsonl"), interaction -> {
                if (!"JDBC_EXECUTE".equals(s(interaction,"category"))) return;
                var m = WRITE.matcher(s(interaction,"sql"));
                if (!m.find()) return;
                var w = copy(interaction,"sequence","callId","snapshotId");
                w.addProperty("action",m.group(1).split("\\s")[0].toUpperCase(Locale.ROOT));
                w.addProperty("table",m.group(2).toLowerCase(Locale.ROOT));
                writes.add(w);
            });
        }
    }
}
