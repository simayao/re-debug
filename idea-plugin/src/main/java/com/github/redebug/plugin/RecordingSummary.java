package com.github.redebug.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;

final class RecordingSummary {
    final Path directory;
    final Properties metadata;

    private RecordingSummary(Path directory, Properties metadata) {
        this.directory = directory;
        this.metadata = metadata;
    }

    static RecordingSummary load(Path directory) throws IOException {
        Properties properties = new Properties();
        Path legacy = directory.resolve("metadata.properties");
        if (Files.isRegularFile(legacy)) {
            try (InputStream input = Files.newInputStream(legacy)) { properties.load(input); }
        }
        if (Files.isRegularFile(directory.resolve("recording.json"))) {
            JsonObject manifest = JsonParser.parseString(new String(
                Files.readAllBytes(directory.resolve("recording.json")), StandardCharsets.UTF_8)).getAsJsonObject();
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
            if (manifest.has("durationNanos")) properties.setProperty("duration.nanos", manifest.get("durationNanos").getAsString());
        }
        return new RecordingSummary(directory, properties);
    }

    String method() {
        return metadata.getProperty("request.method", "?");
    }

    String url() {
        return metadata.getProperty("request.url", "");
    }

    @Override
    public String toString() {
        String started = metadata.getProperty("started.at", directory.getFileName().toString());
        String status = metadata.getProperty("response.status", "?");
        return started + "  " + method() + "  " + status + "  " + url();
    }
}
