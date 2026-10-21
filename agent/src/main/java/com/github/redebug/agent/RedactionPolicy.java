package com.github.redebug.agent;

import com.google.gson.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Shared field-name policy. Raw SQL is retained; positional JDBC parameters are omitted by default. */
final class RedactionPolicy {
    static final String DEFAULT_FIELDS = "password,secret,token,authorization,cookie,credential";
    final List<String> fields;
    RedactionPolicy(String names) {
        List<String> rules = new ArrayList<String>();
        for (String field : (DEFAULT_FIELDS + "," + names).split(",")) {
            if (!field.trim().isEmpty()) rules.add(field.trim().toLowerCase(Locale.ROOT));
        }
        fields = Collections.unmodifiableList(rules);
    }
    boolean sensitive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String rule : fields) if (lower.contains(rule)) return true;
        return false;
    }
    String query(String value) {
        String[] pairs = value.split("&", -1); boolean changed = false;
        for (int i = 0; i < pairs.length; i++) {
            int separator = pairs[i].indexOf('=');
            String key = separator < 0 ? pairs[i] : pairs[i].substring(0, separator);
            try { key = URLDecoder.decode(key, "UTF-8"); }
            catch (Exception invalid) { continue; }
            if (sensitive(key)) { pairs[i] = (separator < 0 ? pairs[i] : pairs[i].substring(0, separator)) + "=%3Credacted%3E"; changed = true; }
        }
        return changed ? String.join("&", pairs) : value;
    }
    byte[] body(byte[] value, String contentType) {
        if (value.length == 0) return value;
        String type = contentType.toLowerCase(Locale.ROOT);
        if (!type.contains("json") && !type.startsWith("application/x-www-form-urlencoded")) return value;
        String text = new String(value, StandardCharsets.UTF_8);
        if (type.contains("charset=") && !type.matches(".*charset=\"?utf-8\"?\\s*(;.*)?"))
            return "<redacted: unsupported body charset>".getBytes(StandardCharsets.UTF_8);
        if (type.startsWith("application/x-www-form-urlencoded")) {
            String redacted = query(text);
            return redacted.equals(text) ? value : redacted.getBytes(StandardCharsets.UTF_8);
        }
        try {
            JsonElement json = JsonParser.parseString(text);
            return redact(json, 0) ? json.toString().getBytes(StandardCharsets.UTF_8) : value;
        } catch (RuntimeException | StackOverflowError invalid) {
            return "<redacted: invalid or excessively deep JSON>".getBytes(StandardCharsets.UTF_8);
        }
    }
    private boolean redact(JsonElement element, int depth) {
        if (depth > 64) throw new IllegalArgumentException("JSON depth limit");
        boolean changed = false;
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                if (sensitive(entry.getKey())) { entry.setValue(new JsonPrimitive("<redacted>")); changed = true; }
                else changed |= redact(entry.getValue(), depth + 1);
            }
        } else if (element.isJsonArray()) for (JsonElement value : element.getAsJsonArray()) changed |= redact(value, depth + 1);
        return changed;
    }
}
