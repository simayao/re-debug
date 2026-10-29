package com.github.redebug.plugin;

import java.util.*;

/** Offline analysis uses captured values only; durations are inclusive and can overlap across threads. */
final class RecordingAnalysis {
    private RecordingAnalysis() {}
    static List<CallNode> slowest(RequestTrace trace) {
        return trace.calls.values().stream().filter(call -> call.endSequence > 0)
            .sorted(Comparator.comparingLong((CallNode call) -> call.durationNanos).reversed()).limit(100).toList();
    }
    static List<CallNode> failures(RequestTrace trace) {
        return trace.calls.values().stream().filter(call -> call.failed).limit(100).toList();
    }

    static String path(RequestTrace trace, CallNode call) {
        List<String> path = new ArrayList<>(); Set<Long> visited = new HashSet<>();
        while (call != null && path.size() < 128 && visited.add(call.callId)) { path.add(call.label()); call = trace.calls.get(call.parentCallId); }
        Collections.reverse(path);
        return String.join(" → ", path);
    }

    private record Method(String owner, String name, String descriptor) {
        @Override public String toString() { return owner + "#" + name + descriptor; }
    }
    private static final class Aggregate {
        long count, failed, nanos;
        CallNode first;
        @Override public String toString() { return String.format(Locale.ROOT, "%d / %d / %.3f ms", count, failed, nanos / 1_000_000d); }
    }
    private static Map<Method, Aggregate> aggregate(RequestTrace trace) {
        Map<Method, Aggregate> result = new LinkedHashMap<>();
        for (CallNode call : trace.calls.values()) {
            HistoryIndex.checkCancelled();
            Aggregate value = result.computeIfAbsent(new Method(call.className, call.methodName, call.descriptor), ignored -> new Aggregate());
            value.count++; if (call.failed) value.failed++; value.nanos += call.durationNanos;
            if (value.first == null) value.first = call;
        }
        return result;
    }

    static String compare(RequestTrace left, RequestTrace right) {
        Map<Method, Aggregate> before = aggregate(left), after = aggregate(right);
        Set<Method> methods = new LinkedHashSet<>(before.keySet()); methods.addAll(after.keySet());
        StringBuilder text = new StringBuilder(ReDebugBundle.message("Comparison: calls / failures / inclusive time. Variable comparison uses the first captured frame of the first call per method; concurrent calls may not correspond."));
        text.append('\n').append(left.directory.getFileName()).append(" → ").append(right.directory.getFileName()).append('\n');
        text.append(ReDebugBundle.message("Capture diagnostics: %s / %s", left.diagnostics.size(), right.diagnostics.size())).append('\n');
        int emitted = 0;
        for (Method method : methods) {
            HistoryIndex.checkCancelled();
            if (++emitted > 200) { text.append(ReDebugBundle.message("Comparison limited to 200 methods.")); break; }
            Aggregate a = before.get(method), b = after.get(method);
            text.append('\n').append(method).append('\n').append(a == null ? "—" : a).append(" → ").append(b == null ? "—" : b).append('\n');
            Map<String, String> av = variables(left, a), bv = variables(right, b);
            Set<String> names = new LinkedHashSet<>(av.keySet()); names.addAll(bv.keySet());
            for (String name : names) {
                String old = av.getOrDefault(name, ReDebugBundle.message("not captured"));
                String current = bv.getOrDefault(name, ReDebugBundle.message("not captured"));
                if (!old.equals(current)) text.append("  ").append(name).append(": ").append(old).append(" → ").append(current).append('\n');
            }
        }
        return text.toString();
    }

    private static Map<String, String> variables(RequestTrace trace, Aggregate aggregate) {
        if (aggregate == null) return Map.of();
        List<FrameSnapshot> frames = trace.frames.getOrDefault(aggregate.first.callId, List.of());
        if (frames.isEmpty()) return Map.of();
        FrameSnapshot first = frames.stream().min(Comparator.comparingLong(frame -> frame.snapshotId)).orElseThrow();
        Map<String, String> values = new LinkedHashMap<>();
        for (CapturedValue value : first.variables) {
            String json = String.valueOf(value.value);
            // Do not silently treat two different long values with the same prefix as equal.
            if (json.length() > 2048) json = json.substring(0, 2048) + "… [SHA-256 " + digest(json) + "]";
            values.put(value.name, json);
        }
        return values;
    }
    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
