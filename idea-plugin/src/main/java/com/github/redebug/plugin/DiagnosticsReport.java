package com.github.redebug.plugin;

import com.google.gson.*;
import java.util.List;

/** Allowlist export: excludes credentials, paths, requests, business values and raw error messages. */
final class DiagnosticsReport {
    private DiagnosticsReport() {}
    static String create(RecorderSettings.Data settings, List<JsonObject> statuses) {
        JsonObject report = new JsonObject(); report.addProperty("schemaVersion", 1);
        report.addProperty("createdAt", java.time.Instant.now().toString());
        JsonObject limits = new JsonObject();
        limits.addProperty("admissionPolicy", "skip".equals(settings.admissionPolicy) ? "skip" : "wait");
        limits.addProperty("admissionWaitMillis", settings.admissionWaitMillis);
        limits.addProperty("maxBufferedBytes", settings.maxBufferedBytes);
        limits.addProperty("maxConcurrentRecordings", settings.maxConcurrentRecordings);
        limits.addProperty("minFreeDiskBytes", settings.minFreeDiskBytes);
        report.add("configuredLimits", limits);
        JsonArray services = new JsonArray();
        for (JsonObject source : statuses) {
            JsonObject service = new JsonObject();
            for (String key : new String[]{"protocolVersion", "inFlight", "maxConcurrentRecordings", "bufferedBytes", "maxBufferedBytes",
                    "pendingAsync", "completedRecordings", "failedRecordings", "interruptedAdmissions", "skippedAdmissions",
                    "timedOutAdmissions", "waitingAdmissions", "writerQueueDepth"}) {
                JsonElement value = source.get(key);
                if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) service.add(key, value.deepCopy());
            }
            String state = source.has("state") ? source.get("state").getAsString() : "unknown";
            if (!List.of("idle", "armed", "continuous", "recording", "waiting", "writing", "failed", "preparing", "unavailable").contains(state)) state = "unknown";
            service.addProperty("state", state);
            service.addProperty("hasError", source.has("lastError") && !source.get("lastError").getAsString().isEmpty());
            services.add(service);
        }
        report.add("services", services);
        return new GsonBuilder().setPrettyPrinting().create().toJson(report);
    }
}
