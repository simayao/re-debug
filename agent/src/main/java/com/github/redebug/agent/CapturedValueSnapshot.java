package com.github.redebug.agent;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/** Freezes a bounded value into immutable JSON while the historical frame is being captured. */
final class CapturedValueSnapshot {
    static final int MAX_CHARACTERS = 64 * 1024;
    private static final int MAX_DEPTH = 3;
    private static final int MAX_ITEMS = 50;
    private static final int MAX_NODES = 256;

    private CapturedValueSnapshot() {}

    static String capture(Object value) {
        return capture(value, MAX_CHARACTERS);
    }

    static String capture(Object value, int maxCharacters) {
        Encoder encoder = new Encoder(Math.min(MAX_CHARACTERS, maxCharacters));
        try {
            encoder.value(value, 0);
            return encoder.json.toString();
        } catch (CaptureLimit limit) {
            return "{\"truncated\":true}";
        } catch (Throwable unavailable) {
            return "\"<unavailable>\"";
        }
    }

    private static final class Encoder {
        private final StringBuilder json = new StringBuilder();
        private final IdentityHashMap<Object, Integer> seen = new IdentityHashMap<>();
        private final int maxCharacters;
        private int nodes;

        Encoder(int maxCharacters) { this.maxCharacters = maxCharacters; }

        private void add(String text) {
            if (json.length() + text.length() > maxCharacters) throw new CaptureLimit();
            json.append(text);
        }

        private void quote(String text) {
            add("\"");
            int count = Math.min(text.length(), 4096);
            for (int i = 0; i < count; i++) {
                char character = text.charAt(i);
                switch (character) {
                    case '"': add("\\\""); break;
                    case '\\': add("\\\\"); break;
                    case '\n': add("\\n"); break;
                    case '\r': add("\\r"); break;
                    case '\t': add("\\t"); break;
                    default:
                        if (character < 0x20) add(String.format("\\u%04x", (int) character));
                        else add(String.valueOf(character));
                }
            }
            if (text.length() > count) add("<truncated>");
            add("\"");
        }

        private void value(Object value, int depth) {
            if (++nodes > MAX_NODES) throw new CaptureLimit();
            if (value == null) { add("null"); return; }
            if (value instanceof Double && !Double.isFinite(((Double) value).doubleValue())
                || value instanceof Float && !Float.isFinite(((Float) value).floatValue())) {
                quote(String.valueOf(value)); return;
            }
            if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value instanceof Float || value instanceof Double) {
                add(String.valueOf(value)); return;
            }
            if (value instanceof String || value instanceof Character) { quote(String.valueOf(value)); return; }
            if (value instanceof Enum<?>) { quote(((Enum<?>) value).name()); return; }
            // Exact JDK classes only: never call an application's overridden toString/iterator/getter.
            Class<?> type = value.getClass();
            if (type == StringBuilder.class) {
                StringBuilder text = (StringBuilder) value;
                quote(text.substring(0, Math.min(4096, text.length())) + (text.length() > 4096 ? "<truncated>" : ""));
                return;
            }
            if (type == StringBuffer.class) {
                StringBuffer text = (StringBuffer) value;
                synchronized (text) {
                    quote(text.substring(0, Math.min(4096, text.length())) + (text.length() > 4096 ? "<truncated>" : ""));
                }
                return;
            }
            Integer existing = seen.get(value);
            if (existing != null) { add("{\"ref\":" + existing + "}"); return; }
            int id = seen.size() + 1;
            seen.put(value, id);
            add("{\"type\":"); quote(type.getName()); add(",\"objectId\":" + id);
            if (depth >= MAX_DEPTH) { add(",\"truncated\":true}"); return; }
            if (type.isArray()) {
                add(",\"items\":[");
                int length = Array.getLength(value), count = Math.min(length, MAX_ITEMS);
                for (int i = 0; i < count; i++) {
                    if (i > 0) add(",");
                    value(Array.get(value, i), depth + 1);
                }
                add("]");
                if (length > count) add(",\"truncated\":true");
            } else if (safeContainer(type) && value instanceof Map<?, ?>) {
                add(",\"items\":[");
                Iterator<? extends Map.Entry<?, ?>> iterator = ((Map<?, ?>) value).entrySet().iterator();
                int count = 0;
                while (count < MAX_ITEMS && iterator.hasNext()) {
                    if (count++ > 0) add(",");
                    Map.Entry<?, ?> entry = iterator.next();
                    Object key = entry.getKey();
                    add("{\"key\":"); value(key, depth + 1); add(",\"value\":");
                    if (key instanceof String && sensitive((String) key)) quote("<redacted>");
                    else value(entry.getValue(), depth + 1);
                    add("}");
                }
                add("]");
                if (iterator.hasNext()) add(",\"truncated\":true");
            } else if (safeContainer(type) && value instanceof Iterable<?>) {
                add(",\"items\":[");
                Iterator<?> iterator = ((Iterable<?>) value).iterator();
                int count = 0;
                while (count < MAX_ITEMS && iterator.hasNext()) {
                    if (count++ > 0) add(",");
                    value(iterator.next(), depth + 1);
                }
                add("]");
                if (iterator.hasNext()) add(",\"truncated\":true");
            } else {
                add(",\"fields\":{");
                int count = 0;
                boolean truncated = false;
                for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                    for (Field field : current.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers())) continue;
                        if (count >= MAX_ITEMS) { truncated = true; break; }
                        if (count++ > 0) add(",");
                        quote(field.getName()); add(":");
                        if (sensitive(field.getName())) { quote("<redacted>"); continue; }
                        Object fieldValue;
                        try {
                            if (!field.isAccessible()) field.setAccessible(true);
                            fieldValue = field.get(value);
                        } catch (Throwable inaccessible) {
                            quote("<inaccessible>"); continue;
                        }
                        value(fieldValue, depth + 1);
                    }
                    if (truncated) break;
                }
                add("}");
                if (truncated) add(",\"truncated\":true");
            }
            add("}");
        }
    }

    private static boolean safeContainer(Class<?> type) {
        String name = type.getName();
        return name.equals("java.util.ArrayList") || name.equals("java.util.LinkedList")
            || name.equals("java.util.Arrays$ArrayList") || name.equals("java.util.HashMap")
            || name.equals("java.util.LinkedHashMap") || name.equals("java.util.TreeMap")
            || name.equals("java.util.HashSet") || name.equals("java.util.LinkedHashSet")
            || name.equals("java.util.TreeSet") || name.equals("java.util.concurrent.CopyOnWriteArrayList")
            || name.equals("java.util.Collections$SingletonList") || name.equals("java.util.Collections$EmptyList")
            || name.equals("java.util.Collections$SingletonMap") || name.equals("java.util.Collections$EmptyMap")
            || name.equals("java.util.ImmutableCollections$List12") || name.equals("java.util.ImmutableCollections$ListN")
            || name.equals("java.util.ImmutableCollections$Map1") || name.equals("java.util.ImmutableCollections$MapN")
            || name.equals("java.util.ImmutableCollections$Set12") || name.equals("java.util.ImmutableCollections$SetN");
    }

    private static boolean sensitive(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("password") || lower.contains("secret") || lower.contains("token")
            || lower.contains("authorization") || lower.contains("cookie") || lower.contains("credential");
    }

    private static final class CaptureLimit extends RuntimeException {
        CaptureLimit() { super(null, null, false, false); }
    }
}
