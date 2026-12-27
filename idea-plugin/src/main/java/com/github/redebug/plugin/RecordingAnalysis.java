package com.github.redebug.plugin;

import java.util.*;

/** Offline analysis uses captured values only; durations are inclusive and can overlap across threads. */
final class RecordingAnalysis {
    private RecordingAnalysis() {}
    static OptionalLong selfTime(RequestTrace trace, CallNode call) {
        if (call.endSequence <= 0 || call.threadId == 0 || call.durationNanos < 0) return OptionalLong.empty();
        long remaining = call.durationNanos;
        for (long id : call.children) {
            var child = trace.calls.get(id);
            if (child == null || child.threadId == 0) return OptionalLong.empty();
            if (!call.sameThread(child)) continue;
            if (child.endSequence <= 0 || child.durationNanos < 0 || remaining < child.durationNanos)
                return OptionalLong.empty();
            remaining -= child.durationNanos;
        }
        return OptionalLong.of(remaining);
    }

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
        CallNode first, firstFailure;
        @Override public String toString() { return String.format(Locale.ROOT, "%d / %d / %.3f ms", count, failed, nanos / 1_000_000d); }
    }
    private static Map<Method, Aggregate> aggregate(RequestTrace trace) {
        Map<Method, Aggregate> result = new LinkedHashMap<>();
        for (CallNode call : trace.calls.values()) {
            HistoryIndex.checkCancelled();
            Aggregate value = result.computeIfAbsent(new Method(call.className, call.methodName, call.descriptor), ignored -> new Aggregate());
            value.count++;
            if (call.failed) {
                value.failed++;
                if (value.firstFailure == null) value.firstFailure = call;
            }
            value.nanos += call.durationNanos;
            if (value.first == null) value.first = call;
        }
        return result;
    }

    record Difference(String method, long failureIncrease, long callDelta, long nanosDelta,
                      String details, CallNode failure) {}

    static List<Difference> differences(RequestTrace left, RequestTrace right) {
        Map<Method, Aggregate> before = aggregate(left), after = aggregate(right);
        Set<Method> methods = new LinkedHashSet<>(before.keySet());
        methods.addAll(after.keySet());
        List<Difference> differences = new ArrayList<>();
        for (Method method : methods) {
            HistoryIndex.checkCancelled();
            Aggregate a = before.getOrDefault(method, new Aggregate());
            Aggregate b = after.getOrDefault(method, new Aggregate());
            long failureIncrease = b.failed - a.failed;
            StringBuilder details = new StringBuilder().append(method).append('\n')
                .append(a).append(" → ").append(b).append('\n');
            if (b.firstFailure != null) {
                details.append(path(right, b.firstFailure)).append('\n')
                    .append(b.firstFailure.failureMessage).append('\n');
            }
            Map<String, String> av = variables(left, a), bv = variables(right, b);
            Set<String> names = new LinkedHashSet<>(av.keySet());
            names.addAll(bv.keySet());
            boolean sourceChanged = sourceChanged(a.first, b.first);
            if (sourceChanged) details.append(ReDebugBundle.message("recording.sourceChanged")).append('\n');
            boolean variablesChanged = false;
            for (String name : names) {
                if (sourceChanged) break;
                if (!av.containsKey(name) || !bv.containsKey(name)) {
                    details.append("  ").append(name).append(" · ").append(ReDebugBundle.message("not captured")).append('\n');
                    continue;
                }
                String old = av.getOrDefault(name, ReDebugBundle.message("not captured"));
                String current = bv.getOrDefault(name, ReDebugBundle.message("not captured"));
                if (!old.equals(current)) {
                    variablesChanged = true;
                    details.append("  ").append(name).append(": ").append(old).append(" → ").append(current).append('\n');
                }
            }
            if (failureIncrease != 0 || a.count != b.count || a.nanos != b.nanos || variablesChanged || sourceChanged) {
                differences.add(new Difference(method.toString(), failureIncrease, b.count - a.count,
                    b.nanos - a.nanos, details.toString(), b.firstFailure));
            }
        }
        differences.sort(Comparator.comparing((Difference row) -> row.failureIncrease() > 0).reversed()
            .thenComparing(Comparator.comparingLong((Difference row) -> Math.abs(row.callDelta())).reversed())
            .thenComparing(Comparator.comparingLong((Difference row) -> Math.abs(row.nanosDelta())).reversed())
            .thenComparing(Difference::method));
        return differences;
    }

    record FirstChange(String message, String detail, Long snapshot) {}
    record Comparison(List<Difference> differences, FirstChange firstChange) {}

    static Comparison compare(RequestTrace baseline, RequestTrace current) {
        return new Comparison(differences(baseline, current), firstChange(baseline, current));
    }

    static FirstChange firstChange(RequestTrace baseline, RequestTrace current) {
        List<CallNode> before = orderedCalls(baseline), after = orderedCalls(current);
        if (!alignable(before) || !alignable(after) || incomplete(baseline) || incomplete(current)) {
            return new FirstChange("recording.alignmentUnavailable", "", null);
        }
        Map<Long, Integer> baselinePositions = new HashMap<>(), currentPositions = new HashMap<>();
        for (int i = 0; i < Math.max(before.size(), after.size()); i++) {
            HistoryIndex.checkCancelled();
            CallNode left = i < before.size() ? before.get(i) : null;
            CallNode right = i < after.size() ? after.get(i) : null;
            List<FrameSnapshot> frames = right == null ? List.of() : current.frames.getOrDefault(right.callId, List.of());
            if (left == null || right == null || !identity(left).equals(identity(right))
                    || !Objects.equals(baselinePositions.get(left.parentCallId), currentPositions.get(right.parentCallId))) {
                return new FirstChange("recording.callChanged", (left == null ? "∅" : left.label())
                    + " → " + (right == null ? "∅" : right.label()), frames.isEmpty() ? null : frames.get(0).snapshotId);
            }
            if (sourceChanged(left, right))
                return new FirstChange("recording.sourceChanged", right.label(), null);
            baselinePositions.put(left.callId, i);
            currentPositions.put(right.callId, i);
            List<FrameSnapshot> previous = baseline.frames.getOrDefault(left.callId, List.of());
            for (int j = 0; j < Math.min(previous.size(), frames.size()); j++) {
                HistoryIndex.checkCancelled();
                FrameSnapshot a = previous.get(j), b = frames.get(j);
                if (!a.metadataAvailable || !b.metadataAvailable || a.line != b.line) break;
                Map<String, CapturedValue> values = new HashMap<>();
                for (CapturedValue value : a.variables) values.put(value.name, value);
                for (CapturedValue value : b.variables) {
                    CapturedValue prior = values.get(value.name);
                    if (prior != null && !Objects.equals(prior.value, value.value)) {
                        return new FirstChange("recording.variableChanged", right.label() + " · " + value.name, b.snapshotId);
                    }
                }
            }
            if (left.failed != right.failed && left.endSequence > 0 && right.endSequence > 0) {
                return new FirstChange("recording.failureChanged", right.label(),
                    frames.isEmpty() ? null : frames.get(frames.size() - 1).snapshotId);
            }
        }
        return new FirstChange("recording.noAlignedChange", "", null);
    }

    private static List<CallNode> orderedCalls(RequestTrace trace) {
        return trace.calls.values().stream().sorted(Comparator.comparingLong(call -> call.startSequence)).toList();
    }

    private static boolean incomplete(RequestTrace trace) {
        return trace.diagnostics.stream().anyMatch(message -> message.startsWith("Capture truncated:")
            || message.contains("corrupt row") || message.startsWith("Missing file: calls.jsonl"));
    }

    private static boolean alignable(List<CallNode> calls) {
        if (calls.isEmpty()) return false;
        long thread = calls.get(0).threadId;
        if (thread == 0) return false;
        Set<Long> seen = new HashSet<>();
        long priorSequence = 0;
        for (CallNode call : calls) {
            if (call.threadId != thread || call.startSequence <= priorSequence
                    || (call.parentCallId != 0 && !seen.contains(call.parentCallId))) return false;
            seen.add(call.callId);
            priorSequence = call.startSequence;
        }
        return true;
    }

    private static boolean sourceChanged(CallNode a, CallNode b) {
        return a != null && b != null && !a.sourceHash.isBlank() && !b.sourceHash.isBlank()
            && !a.sourceHash.equals(b.sourceHash);
    }

    private static Method identity(CallNode call) {
        return new Method(call.className, call.methodName, call.descriptor);
    }

    private static Map<String, String> variables(RequestTrace trace, Aggregate aggregate) {
        if (aggregate.first == null) return Map.of();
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
