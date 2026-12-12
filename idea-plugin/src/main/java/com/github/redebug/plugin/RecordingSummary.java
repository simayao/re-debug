package com.github.redebug.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.util.Properties;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;

final class RecordingSummary {
    final Path directory;
    final Properties metadata;
    final boolean pinned;

    private RecordingSummary(Path directory, Properties metadata) {
        this.directory = directory;
        this.metadata = metadata;
        this.pinned = RecordingFiles.pinned(directory);
    }

    static RecordingSummary load(Path directory) throws IOException {
        Properties properties = new Properties();
        Path legacy = directory.resolve("metadata.properties");
        if (Files.isRegularFile(legacy, LinkOption.NOFOLLOW_LINKS)) {
            try (InputStream input = Files.newInputStream(legacy)) { properties.load(input); }
        }
        if (Files.isRegularFile(directory.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)) {
            JsonObject manifest = JsonParser.parseString(new String(
                Files.readAllBytes(directory.resolve("recording.json")), StandardCharsets.UTF_8)).getAsJsonObject();
            if (manifest.has("id")) properties.setProperty("recording.id", manifest.get("id").getAsString());
            if (manifest.has("correlationId")) properties.setProperty("correlation.id", manifest.get("correlationId").getAsString());
            if (manifest.has("debugRequestId")) properties.setProperty("debug.request.id", manifest.get("debugRequestId").getAsString());
            JsonObject trace = manifest.getAsJsonObject("httpTrace");
            if (trace != null) for (String key : new String[]{"traceId", "spanId", "parentSpanId"})
                if (trace.has(key)) properties.setProperty("httpTrace." + key, trace.get(key).getAsString());
            JsonObject service = manifest.getAsJsonObject("service");
            if (service != null) {
                for (String[] field : new String[][] {{"name", "service.name"}, {"module", "service.module"},
                    {"mainClass", "service.main.class"}, {"processId", "service.process.id"}, {"instanceId", "service.instance.id"}}) {
                    if (service.has(field[0]) && !service.get(field[0]).isJsonNull()) properties.setProperty(field[1], service.get(field[0]).getAsString());
                }
            }
            JsonObject request = manifest.getAsJsonObject("request");
            JsonObject response = manifest.getAsJsonObject("response");
            properties.setProperty("schema.version", "2");
            if (manifest.has("startedAt")) properties.setProperty("started.at", manifest.get("startedAt").getAsString());
            if (request != null) {
                if (request.has("method")) properties.setProperty("request.method", request.get("method").getAsString());
                if (request.has("url")) properties.setProperty("request.url", request.get("url").getAsString());
                if (request.has("redacted")) properties.setProperty("request.redacted", request.get("redacted").getAsString());
                if (request.has("bodyTruncated")) properties.setProperty("request.body.truncated", request.get("bodyTruncated").getAsString());
                if (request.has("metadataTruncated")) properties.setProperty("request.metadata.truncated", request.get("metadataTruncated").getAsString());
            }
            if (response != null && response.has("status")) properties.setProperty("response.status", response.get("status").getAsString());
            if (response != null && response.has("dispatchStatus"))
                properties.setProperty("response.dispatch.status", response.get("dispatchStatus").getAsString());
            if (manifest.has("durationNanos")) properties.setProperty("duration.nanos", manifest.get("durationNanos").getAsString());
        }
        if ("-1".equals(properties.getProperty("response.status"))) properties.remove("response.status");
        return new RecordingSummary(directory, properties);
    }

    String method() {
        return metadata.getProperty("request.method", "?");
    }

    String url() {
        return metadata.getProperty("request.url", "");
    }

    String correlationId() { return metadata.getProperty("correlation.id", ""); }

    String serviceName() { return metadata.getProperty("service.name", "Unknown service"); }

    @Override
    public String toString() {
        String started = metadata.getProperty("started.at", directory.getFileName().toString());
        String status = metadata.getProperty("response.status", "?");
        return serviceName() + "  " + metadata.getProperty("service.module", "") + "  "
            + metadata.getProperty("service.main.class", "") + "  " + metadata.getProperty("service.process.id", "") + "  " + correlationId() + "  " + started + "  " + method() + "  " + status + "  " + url();
    }
}
