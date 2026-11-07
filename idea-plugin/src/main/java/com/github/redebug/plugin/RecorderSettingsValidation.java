package com.github.redebug.plugin;

import java.nio.file.Files;
import java.nio.file.Path;

/** Validation has no access to persisted state; rejected drafts cannot partly save settings. */
final class RecorderSettingsValidation {
    record Draft(String port, String concurrency, String asyncWait, String output, String historicalRoot,
                 String baseUrl, String method, String path, String header, String headerValue) {}
    record Values(int port, int concurrency, long asyncWait) {}
    static final class Invalid extends IllegalArgumentException {
        final String field;
        Invalid(String field, String message) { super(ReDebugBundle.message(message)); this.field = field; }
    }

    static Values validate(Draft draft, boolean checkFiles) {
        int port = (int) number("port", draft.port, 1, 65535, "Control port must be between 1 and 65535.");
        int concurrency = (int) number("concurrency", draft.concurrency, 1, 1024, "Concurrent recordings must be between 1 and 1024.");
        long wait = number("asyncWait", draft.asyncWait, 100, 3_600_000, "Async wait must be between 100 and 3600000 milliseconds.");
        if (draft.output.isBlank()) throw new Invalid("output", "Recordings directory is required.");
        path("output", draft.output);
        if (!draft.historicalRoot.isBlank()) {
            Path root = path("historicalRoot", draft.historicalRoot);
            if (checkFiles && !Files.isDirectory(root))
                throw new Invalid("historicalRoot", "Historical source root must be an existing checkout directory.");
        }
        if (!draft.baseUrl.isBlank()) {
            try { RequestReplayer.validateBaseUrl(draft.baseUrl.trim()); }
            catch (IllegalArgumentException invalid) { throw new Invalid("baseUrl", invalid.getMessage()); }
        }
        String method = draft.method.trim(), uri = draft.path.trim();
        String header = draft.header.trim(), value = draft.headerValue.trim();
        if (!method.isEmpty() && !method.matches("[A-Za-z]+")) throw new Invalid("method", "Invalid record method.");
        if (!uri.isEmpty() && (!uri.startsWith("/") || uri.contains("?") || uri.contains("#")))
            throw new Invalid("path", "Record path must start with / and exclude query and fragment.");
        if (header.isEmpty() != value.isEmpty()) throw new Invalid(header.isEmpty() ? "header" : "headerValue", "Match header name and value are both required.");
        if (!header.isEmpty() && !header.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) throw new Invalid("header", "Invalid match header name.");
        String[] names = {"method", "path", "header", "headerValue"};
        String[] fields = {draft.method, draft.path, draft.header, draft.headerValue};
        for (int i = 0; i < fields.length; i++)
            if (fields[i].length() > 4096 || fields[i].contains("\r") || fields[i].contains("\n"))
                throw new Invalid(names[i], "Invalid request filter.");
        return new Values(port, concurrency, wait);
    }

    private static Path path(String field, String value) {
        try { return Path.of(value.trim()); }
        catch (java.nio.file.InvalidPathException invalid) { throw new Invalid(field, "Invalid directory path."); }
    }
    private static long number(String field, String text, long min, long max, String message) {
        try {
            long value = Long.parseLong(text.trim());
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException invalid) { /* Report the supported range. */ }
        throw new Invalid(field, message);
    }
}
