package com.github.redebug.agent;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class Recorder {
    enum State { IDLE, ARMED, RECORDING }

    private static final AtomicReference<State> STATE = new AtomicReference<State>(State.IDLE);
    private static final ThreadLocal<Recording> ACTIVE = new ThreadLocal<Recording>();
    private static volatile AgentConfig config;
    private static volatile String lastRecording = "";
    private static volatile Path replaySource;

    private Recorder() {}

    static void initialize(AgentConfig agentConfig) {
        config = agentConfig;
    }

    public static int maxBodyBytes() {
        AgentConfig current = config;
        return current == null ? 1024 * 1024 : current.maxBodyBytes;
    }

    static boolean armNext() {
        replaySource = null;
        return STATE.compareAndSet(State.IDLE, State.ARMED);
    }

    static boolean armReplay(Path source) {
        if (source == null || !Files.isRegularFile(source.resolve("interactions.jsonl"))) return false;
        if (!STATE.compareAndSet(State.IDLE, State.ARMED)) return false;
        replaySource = source;
        return true;
    }

    static void disarm() {
        STATE.compareAndSet(State.ARMED, State.IDLE);
        replaySource = null;
    }

    static String status() {
        return STATE.get().name().toLowerCase();
    }

    static String lastRecording() {
        return lastRecording;
    }

    public static RequestScope begin(RequestCapture request) {
        if (!STATE.compareAndSet(State.ARMED, State.RECORDING)) return RequestScope.ignored();
        Path source = replaySource;
        replaySource = null;
        Recording recording = new Recording(request, config, ReplayValues.load(source));
        ACTIVE.set(recording);
        return new RequestScope(recording);
    }

    public static void finish(RequestScope scope, Object response, Throwable failure) {
        if (scope == null || scope.recording == null) return;
        try {
            scope.recording.finish(responseStatus(response), failure);
            scope.recording.requestFinished = true;
            persistWhenComplete(scope.recording);
        } catch (Throwable writeFailure) {
            System.err.println("[ReDebug] Cannot persist recording: " + writeFailure);
        } finally {
            ACTIVE.remove();
            STATE.set(State.IDLE);
        }
    }

    public static MethodScope methodEnter(String className, String methodName, String descriptor) {
        return methodEnter(className, methodName, descriptor, null, new Object[0]);
    }

    public static MethodScope methodEnter(String className, String methodName, String descriptor,
                                          Object receiver, Object[] arguments) {
        Recording recording = ACTIVE.get();
        if (recording == null) return MethodScope.ignored();
        return recording.enter(className, methodName, descriptor, receiver, arguments);
    }

    public static void methodExit(MethodScope scope, Throwable failure) {
        methodExit(scope, null, failure);
    }

    public static void methodExit(MethodScope scope, Object returnValue, Throwable failure) {
        if (scope == null || scope.recording == null) return;
        scope.recording.exit(scope, returnValue, failure);
    }

    public static void line(MethodScope scope, int line, String[] names, Object[] values) {
        if (scope == null || scope.recording == null) return;
        scope.recording.snapshot(scope, line, names, values);
    }

    public static AsyncToken captureAsync() {
        Recording recording = ACTIVE.get();
        if (recording == null) return new AsyncToken(null, 0L);
        Deque<Long> stack = recording.callStacks.get();
        recording.pendingAsync.incrementAndGet();
        return new AsyncToken(recording, stack.isEmpty() ? 0L : stack.peekLast().longValue());
    }

    public static AsyncScope resumeAsync(AsyncToken token) {
        Recording previous = ACTIVE.get();
        if (token == null || token.recording == null) return new AsyncScope(previous, null);
        ACTIVE.set(token.recording);
        Deque<Long> stack = token.recording.callStacks.get();
        stack.clear();
        if (token.parentCallId != 0L) stack.addLast(Long.valueOf(token.parentCallId));
        return new AsyncScope(previous, token.recording);
    }

    public static void closeAsync(AsyncScope scope) {
        if (scope == null) return;
        if (scope.resumed != null) {
            scope.resumed.callStacks.remove();
            scope.resumed.lastSnapshots.remove();
            scope.resumed.pendingAsync.decrementAndGet();
            persistWhenComplete(scope.resumed);
        }
        if (scope.previous == null) ACTIVE.remove(); else ACTIVE.set(scope.previous);
    }

    private static void persistWhenComplete(Recording recording) {
        if (!recording.requestFinished || recording.pendingAsync.get() != 0L) return;
        synchronized (recording) {
            if (recording.written || recording.pendingAsync.get() != 0L) return;
            recording.written = true;
            try { lastRecording = RecordingWriter.write(recording).toString(); }
            catch (Throwable failure) { System.err.println("[ReDebug] Cannot persist recording: " + failure); }
        }
    }

    static String timeValue(String source, String actualValue) {
        Recording recording = ACTIVE.get();
        if (recording == null) return actualValue;
        String value = recording.replayValues.next(source, actualValue);
        Map<String, String> fields = new LinkedHashMap<String, String>();
        fields.put("source", source);
        fields.put("value", value);
        recording.interaction("TIME", fields);
        return value;
    }

    static void interaction(String kind, Map<String, String> fields) {
        Recording recording = ACTIVE.get();
        if (recording != null) recording.interaction(kind, fields);
    }

    static String safeValue(Object value) {
        if (value == null) return "null";
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean
            || value instanceof Character || value instanceof Enum<?>) return limit(String.valueOf(value));
        if (value instanceof byte[]) return "byte[" + ((byte[]) value).length + "]";
        if (value instanceof java.util.Date || value instanceof java.time.temporal.TemporalAccessor) {
            return limit(String.valueOf(value));
        }
        return value.getClass().getName();
    }

    private static String limit(String value) {
        if (value == null) return "null";
        return value.length() <= 4096 ? value : value.substring(0, 4096) + "<truncated>";
    }

    private static int responseStatus(Object response) {
        if (response == null) return -1;
        try {
            Method method = response.getClass().getMethod("getStatus");
            Object result = method.invoke(response);
            return result instanceof Number ? ((Number) result).intValue() : -1;
        } catch (ReflectiveOperationException ignored) {
            return -1;
        }
    }

    public static final class RequestScope {
        private final Recording recording;

        private RequestScope(Recording recording) {
            this.recording = recording;
        }

        static RequestScope ignored() {
            return new RequestScope(null);
        }
    }

    public static final class AsyncToken {
        private final Recording recording;
        private final long parentCallId;
        private AsyncToken(Recording recording, long parentCallId) {
            this.recording = recording; this.parentCallId = parentCallId;
        }
    }

    public static final class AsyncScope {
        private final Recording previous;
        private final Recording resumed;
        private AsyncScope(Recording previous, Recording resumed) {
            this.previous = previous; this.resumed = resumed;
        }
    }

    public static final class MethodScope {
        private final Recording recording;
        private final long startedNanos;
        private final int depth;
        private final long callId;
        private final long parentCallId;
        private final String className;
        private final String methodName;
        private final String descriptor;

        private MethodScope(Recording recording, long startedNanos, int depth,
                            long callId, long parentCallId,
                            String className, String methodName, String descriptor) {
            this.recording = recording;
            this.startedNanos = startedNanos;
            this.depth = depth;
            this.callId = callId;
            this.parentCallId = parentCallId;
            this.className = className;
            this.methodName = methodName;
            this.descriptor = descriptor;
        }

        static MethodScope ignored() {
            return new MethodScope(null, 0L, 0, 0L, 0L, "", "", "");
        }
    }

    static final class Recording {
        final String id = UUID.randomUUID().toString();
        final long startedEpochMillis = System.currentTimeMillis();
        final long startedNanos = System.nanoTime();
        final RequestCapture request;
        final AgentConfig config;
        final List<TraceEvent> events = new ArrayList<TraceEvent>();
        final List<SnapshotEvent> snapshots = new ArrayList<SnapshotEvent>();
        final List<String> interactions = new ArrayList<String>();
        final ReplayValues replayValues;
        final AtomicLong sequence = new AtomicLong();
        final AtomicLong pendingAsync = new AtomicLong();
        volatile boolean requestFinished;
        boolean written;
        final ThreadLocal<Deque<Long>> callStacks = new ThreadLocal<Deque<Long>>() {
            @Override protected Deque<Long> initialValue() { return new ArrayDeque<Long>(); }
        };
        final ThreadLocal<Long> lastSnapshots = new ThreadLocal<Long>();
        boolean overflow;
        String truncationReason = "";
        long estimatedBytes;
        long durationNanos;
        int responseStatus = -1;
        Throwable failure;

        Recording(RequestCapture request, AgentConfig config, ReplayValues replayValues) {
            this.request = request;
            this.config = config;
            this.replayValues = replayValues;
        }

        synchronized MethodScope enter(String className, String methodName, String descriptor,
                          Object receiver, Object[] arguments) {
            Deque<Long> callStack = callStacks.get();
            int currentDepth = callStack.size();
            long now = System.nanoTime();
            long callId = sequence.incrementAndGet();
            long parentCallId = callStack.isEmpty() ? 0L : callStack.peekLast().longValue();
            callStack.addLast(callId);
            if (events.size() < config.maxEvents) {
                events.add(TraceEvent.enter(callId, now - startedNanos, currentDepth,
                    callId, parentCallId, className, methodName, descriptor, stack(config)));
            } else {
                overflow = true; truncationReason = "maxEvents";
            }
            MethodScope scope = new MethodScope(this, now, currentDepth, callId, parentCallId,
                className, methodName, descriptor);
            List<String> names = new ArrayList<String>();
            List<Object> values = new ArrayList<Object>();
            if (receiver != null) { names.add("this"); values.add(receiver); }
            if (arguments != null) for (int i = 0; i < arguments.length; i++) {
                names.add("arg" + i);
                values.add(arguments[i]);
            }
            snapshot(scope, -1, names.toArray(new String[names.size()]), values.toArray());
            return scope;
        }

        synchronized void exit(MethodScope scope, Object returnValue, Throwable throwable) {
            Deque<Long> callStack = callStacks.get();
            if (!callStack.isEmpty() && callStack.peekLast().longValue() == scope.callId) {
                callStack.removeLast();
            }
            if (events.size() >= config.maxEvents) {
                overflow = true; truncationReason = "maxEvents";
                return;
            }
            long now = System.nanoTime();
            events.add(TraceEvent.exit(sequence.incrementAndGet(), now - startedNanos,
                scope.depth, scope.callId, scope.parentCallId, scope.className, scope.methodName,
                scope.descriptor, now - scope.startedNanos, returnValue, throwable));
        }

        synchronized void snapshot(MethodScope scope, int line, String[] names, Object[] values) {
            if (events.size() + snapshots.size() >= config.maxEvents) {
                overflow = true; truncationReason = "maxEvents";
                return;
            }
            long estimate = 256L + (names == null ? 0L : names.length * 128L);
            if (estimatedBytes + estimate > config.maxRecordingBytes) {
                overflow = true; truncationReason = "maxRecordingBytes"; return;
            }
            estimatedBytes += estimate;
            long snapshotId = sequence.incrementAndGet();
            snapshots.add(new SnapshotEvent(snapshotId, scope.callId, line,
                System.nanoTime() - startedNanos, new ArrayList<Long>(callStacks.get()), names, values));
            lastSnapshots.set(Long.valueOf(snapshotId));
        }

        void finish(int status, Throwable throwable) {
            durationNanos = System.nanoTime() - startedNanos;
            responseStatus = status;
            failure = throwable;
        }

        synchronized void interaction(String kind, Map<String, String> fields) {
            if (events.size() + interactions.size() >= config.maxEvents) {
                overflow = true; truncationReason = "maxEvents";
                return;
            }
            Deque<Long> stack = callStacks.get();
            long callId = stack.isEmpty() ? 0L : stack.peekLast().longValue();
            Long snapshot = lastSnapshots.get();
            interactions.add(RecordingWriter.interactionJson(sequence.incrementAndGet(),
                System.nanoTime() - startedNanos, callId, snapshot == null ? 0L : snapshot.longValue(), kind, fields));
        }

        private static List<String> stack(AgentConfig config) {
            if (config.stackMode != AgentConfig.StackMode.FULL) return null;
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            List<String> values = new ArrayList<String>(stack.length);
            for (StackTraceElement element : stack) {
                String className = element.getClassName();
                if (!className.startsWith("com.github.redebug.agent.")) {
                    values.add(element.toString());
                }
            }
            return values;
        }
    }

    static final class TraceEvent {
        final long sequence;
        final String kind;
        final long offsetNanos;
        final long durationNanos;
        final long threadId;
        final String threadName;
        final int depth;
        final long callId;
        final long parentCallId;
        final String className;
        final String methodName;
        final String descriptor;
        final String failureType;
        final String failureMessage;
        final Object returnValue;
        final List<String> stack;

        private TraceEvent(long sequence, String kind, long offsetNanos, long durationNanos,
                           int depth, long callId, long parentCallId, String className,
                           String methodName, String descriptor, Object returnValue,
                           Throwable failure, List<String> stack) {
            Thread thread = Thread.currentThread();
            this.sequence = sequence;
            this.kind = kind;
            this.offsetNanos = offsetNanos;
            this.durationNanos = durationNanos;
            this.threadId = thread.getId();
            this.threadName = thread.getName();
            this.depth = depth;
            this.callId = callId;
            this.parentCallId = parentCallId;
            this.className = className;
            this.methodName = methodName;
            this.descriptor = descriptor;
            this.failureType = failure == null ? "" : failure.getClass().getName();
            this.failureMessage = failure == null || failure.getMessage() == null ? "" : failure.getMessage();
            this.returnValue = returnValue;
            this.stack = stack;
        }

        static TraceEvent enter(long sequence, long offsetNanos, int depth,
                                long callId, long parentCallId,
                                String className, String methodName, String descriptor,
                                List<String> stack) {
            return new TraceEvent(sequence, "CALL_START", offsetNanos, -1L, depth,
                callId, parentCallId, className, methodName, descriptor, null, null, stack);
        }

        static TraceEvent exit(long sequence, long offsetNanos, int depth,
                               long callId, long parentCallId,
                               String className, String methodName, String descriptor,
                               long durationNanos, Object returnValue, Throwable failure) {
            return new TraceEvent(sequence, failure == null ? "CALL_END" : "CALL_THROW",
                offsetNanos, durationNanos, depth, callId, parentCallId, className, methodName,
                descriptor, returnValue, failure, null);
        }
    }

    static final class SnapshotEvent {
        final long snapshotId;
        final long callId;
        final int line;
        final long offsetNanos;
        final List<Long> stack;
        final String[] names;
        final Object[] values;

        SnapshotEvent(long snapshotId, long callId, int line, long offsetNanos,
                      List<Long> stack, String[] names, Object[] values) {
            this.snapshotId = snapshotId;
            this.callId = callId;
            this.line = line;
            this.offsetNanos = offsetNanos;
            this.stack = stack;
            this.names = names == null ? new String[0] : names;
            this.values = values == null ? new Object[0] : values;
        }
    }

    static final class RecordingWriter {
        private RecordingWriter() {}

        static Path write(Recording recording) throws IOException {
            Files.createDirectories(recording.config.outputDirectory);
            String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date(recording.startedEpochMillis));
            String directoryName = timestamp + "-" + recording.id.substring(0, 8);
            Path temporary = recording.config.outputDirectory.resolve("." + directoryName + ".tmp");
            Path destination = recording.config.outputDirectory.resolve(directoryName);
            Files.createDirectories(temporary);

            writeManifest(temporary.resolve("recording.json"), recording);
            writeMetadata(temporary.resolve("metadata.properties"), recording);
            writeHeaders(temporary.resolve("request-headers.properties"), recording.request.headers());
            Files.write(temporary.resolve("request-body.bin"), recording.request.body());
            writeEvents(temporary.resolve("trace.jsonl"), recording.events);
            writeEvents(temporary.resolve("calls.jsonl"), recording.events);
            writeSnapshots(temporary.resolve("snapshots.jsonl"), recording.snapshots);
            writeLines(temporary.resolve("interactions.jsonl"), recording.interactions);
            if (recording.failure != null) writeFailure(temporary.resolve("failure.txt"), recording.failure);

            try {
                return Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                return Files.move(temporary, destination);
            }
        }

        private static void writeManifest(Path path, Recording recording) throws IOException {
            StringBuilder json = new StringBuilder(512).append('{');
            append(json, "schemaVersion", 2).append(',');
            append(json, "id", recording.id).append(',');
            append(json, "startedAt", Instant.ofEpochMilli(recording.startedEpochMillis).toString()).append(',');
            append(json, "durationNanos", recording.durationNanos).append(',');
            json.append("\"request\":{");
            append(json, "method", recording.request.method()).append(',');
            append(json, "url", recording.request.url()).append("},");
            json.append("\"response\":{");
            append(json, "status", recording.responseStatus).append("},");
            json.append("\"counts\":{");
            append(json, "calls", recording.events.size()).append(',');
            append(json, "snapshots", recording.snapshots.size()).append(',');
            append(json, "interactions", recording.interactions.size()).append("},");
            json.append("\"truncated\":").append(recording.overflow).append(',');
            append(json, "truncationReason", recording.truncationReason).append(',');
            json.append("\"agentConfig\":{");
            append(json, "maxEvents", recording.config.maxEvents).append(',');
            append(json, "maxRecordingBytes", recording.config.maxRecordingBytes).append(',');
            append(json, "stackMode", recording.config.stackMode.name().toLowerCase()).append("},");
            json.append("\"files\":{\"calls\":\"calls.jsonl\",\"snapshots\":\"snapshots.jsonl\",\"interactions\":\"interactions.jsonl\"}");
            json.append('}');
            Files.write(path, Collections.singletonList(json.toString()), StandardCharsets.UTF_8);
        }

        private static void writeMetadata(Path path, Recording recording) throws IOException {
            Properties properties = new Properties();
            properties.setProperty("schema.version", "1");
            properties.setProperty("id", recording.id);
            properties.setProperty("started.at", Instant.ofEpochMilli(recording.startedEpochMillis).toString());
            properties.setProperty("duration.nanos", Long.toString(recording.durationNanos));
            properties.setProperty("request.method", recording.request.method());
            properties.setProperty("request.url", recording.request.url());
            properties.setProperty("request.body.truncated", Boolean.toString(recording.request.bodyTruncated()));
            properties.setProperty("response.status", Integer.toString(recording.responseStatus));
            properties.setProperty("trace.events", Integer.toString(recording.events.size()));
            properties.setProperty("trace.truncated", Boolean.toString(recording.overflow));
            properties.setProperty("trace.stack.mode", recording.config.stackMode.name().toLowerCase());
            properties.setProperty("interaction.events", Integer.toString(recording.interactions.size()));
            if (recording.failure != null) {
                properties.setProperty("failure.type", recording.failure.getClass().getName());
                properties.setProperty("failure.message",
                    recording.failure.getMessage() == null ? "" : recording.failure.getMessage());
            }
            try (OutputStream output = Files.newOutputStream(path)) {
                properties.store(output, "ReDebug request recording");
            }
        }

        private static void writeHeaders(Path path, Map<String, List<String>> headers) throws IOException {
            Properties properties = new Properties();
            int index = 0;
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                for (String value : entry.getValue()) {
                    properties.setProperty("header." + index + ".name64",
                        encoder.encodeToString(entry.getKey().getBytes(StandardCharsets.UTF_8)));
                    properties.setProperty("header." + index + ".value64",
                        encoder.encodeToString(value.getBytes(StandardCharsets.UTF_8)));
                    index++;
                }
            }
            properties.setProperty("header.count", Integer.toString(index));
            try (OutputStream output = Files.newOutputStream(path)) {
                properties.store(output, "ReDebug request headers");
            }
        }

        private static void writeEvents(Path path, List<TraceEvent> events) throws IOException {
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                for (TraceEvent event : events) {
                    writer.write(toJson(event));
                    writer.newLine();
                }
            }
        }

        private static void writeLines(Path path, List<String> lines) throws IOException {
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                for (String line : lines) {
                    writer.write(line);
                    writer.newLine();
                }
            }
        }

        private static void writeSnapshots(Path path, List<SnapshotEvent> snapshots) throws IOException {
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                for (SnapshotEvent event : snapshots) {
                    StringBuilder json = new StringBuilder(512).append('{');
                    append(json, "snapshotId", event.snapshotId).append(',');
                    append(json, "callId", event.callId).append(',');
                    append(json, "line", event.line).append(',');
                    append(json, "offsetNanos", event.offsetNanos).append(',');
                    json.append("\"stack\":[");
                    for (int i = 0; i < event.stack.size(); i++) {
                        if (i > 0) json.append(',');
                        json.append(event.stack.get(i));
                    }
                    json.append("],\"variables\":[");
                    int count = Math.min(event.names.length, event.values.length);
                    for (int i = 0; i < count; i++) {
                        if (i > 0) json.append(',');
                        json.append('{');
                        append(json, "name", event.names[i]).append(',');
                        json.append("\"value\":");
                        CapturedValueJson.append(json, event.values[i]);
                        json.append('}');
                    }
                    json.append("]}");
                    writer.write(json.toString());
                    writer.newLine();
                }
            }
        }

        static String interactionJson(long sequence, long offsetNanos, long callId, long snapshotId, String kind,
                                      Map<String, String> fields) {
            StringBuilder json = new StringBuilder(256).append('{');
            append(json, "sequence", sequence).append(',');
            append(json, "offsetNanos", offsetNanos).append(',');
            append(json, "callId", callId).append(',');
            append(json, "snapshotId", snapshotId).append(',');
            append(json, "category", kind);
            for (Map.Entry<String, String> field : fields.entrySet()) {
                json.append(',');
                String name = field.getKey();
                if (name.startsWith("parameter.")) name = name.substring("parameter.".length());
                append(json, name, field.getValue());
            }
            return json.append('}').toString();
        }

        private static String toJson(TraceEvent event) {
            StringBuilder json = new StringBuilder(256);
            json.append('{');
            append(json, "sequence", event.sequence).append(',');
            append(json, "kind", event.kind).append(',');
            append(json, "offsetNanos", event.offsetNanos).append(',');
            append(json, "durationNanos", event.durationNanos).append(',');
            append(json, "threadId", event.threadId).append(',');
            append(json, "threadName", event.threadName).append(',');
            append(json, "depth", event.depth).append(',');
            append(json, "callId", event.callId).append(',');
            append(json, "parentCallId", event.parentCallId).append(',');
            append(json, "className", event.className).append(',');
            append(json, "methodName", event.methodName).append(',');
            append(json, "descriptor", event.descriptor);
            if (event.returnValue != null) {
                json.append(",\"returnValue\":");
                CapturedValueJson.append(json, event.returnValue);
            }
            if (!event.failureType.isEmpty()) {
                json.append(',');
                append(json, "failureType", event.failureType).append(',');
                append(json, "failureMessage", event.failureMessage);
            }
            if (event.stack != null) {
                json.append(",\"stack\":[");
                for (int i = 0; i < event.stack.size(); i++) {
                    if (i > 0) json.append(',');
                    quote(json, event.stack.get(i));
                }
                json.append(']');
            }
            return json.append('}').toString();
        }

        private static StringBuilder append(StringBuilder target, String name, String value) {
            quote(target, name).append(':');
            return quote(target, value);
        }

        private static StringBuilder append(StringBuilder target, String name, long value) {
            quote(target, name).append(':').append(value);
            return target;
        }

        private static StringBuilder quote(StringBuilder target, String value) {
            target.append('"');
            for (int i = 0; i < value.length(); i++) {
                char character = value.charAt(i);
                switch (character) {
                    case '"': target.append("\\\""); break;
                    case '\\': target.append("\\\\"); break;
                    case '\n': target.append("\\n"); break;
                    case '\r': target.append("\\r"); break;
                    case '\t': target.append("\\t"); break;
                    default:
                        if (character < 0x20) {
                            target.append(String.format("\\u%04x", (int) character));
                        } else {
                            target.append(character);
                        }
                }
            }
            return target.append('"');
        }

        private static void writeFailure(Path path, Throwable failure) throws IOException {
            StringWriter buffer = new StringWriter();
            failure.printStackTrace(new PrintWriter(buffer));
            try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(path), StandardCharsets.UTF_8))) {
                writer.write(buffer.toString());
            }
        }
    }

    static final class CapturedValueJson {
        private static final int MAX_DEPTH = 3;
        private static final int MAX_ITEMS = 50;

        private CapturedValueJson() {}

        static void append(StringBuilder json, Object value) {
            append(json, value, 0, new IdentityHashMap<Object, Integer>());
        }

        private static void append(StringBuilder json, Object value, int depth,
                                   IdentityHashMap<Object, Integer> seen) {
            if (value == null) { json.append("null"); return; }
            if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value instanceof Float
                || value instanceof Double) { json.append(String.valueOf(value)); return; }
            if (value instanceof Character || value instanceof CharSequence || value instanceof Enum<?>) {
                RecordingWriter.quote(json, limit(String.valueOf(value)));
                return;
            }
            Integer existing = seen.get(value);
            if (existing != null) {
                json.append("{\"ref\":").append(existing.intValue()).append('}');
                return;
            }
            int objectId = seen.size() + 1;
            seen.put(value, Integer.valueOf(objectId));
            json.append('{');
            RecordingWriter.append(json, "type", value.getClass().getName()).append(',');
            RecordingWriter.append(json, "objectId", objectId);
            if (depth >= MAX_DEPTH) { json.append(",\"truncated\":true}"); return; }

            if (value.getClass().isArray()) {
                json.append(",\"items\":[");
                int length = Array.getLength(value);
                int count = Math.min(length, MAX_ITEMS);
                for (int i = 0; i < count; i++) {
                    if (i > 0) json.append(',');
                    append(json, Array.get(value, i), depth + 1, seen);
                }
                json.append(']');
                if (length > count) json.append(",\"truncated\":true");
            } else if (value instanceof Iterable<?>) {
                json.append(",\"items\":[");
                Iterator<?> iterator = ((Iterable<?>) value).iterator();
                int count = 0;
                while (iterator.hasNext() && count < MAX_ITEMS) {
                    if (count++ > 0) json.append(',');
                    append(json, iterator.next(), depth + 1, seen);
                }
                json.append(']');
                if (iterator.hasNext()) json.append(",\"truncated\":true");
            } else {
                json.append(",\"fields\":{");
                boolean first = true;
                int count = 0;
                for (Class<?> type = value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || count >= MAX_ITEMS) continue;
                        if (!first) json.append(',');
                        first = false;
                        count++;
                        RecordingWriter.quote(json, field.getName()).append(':');
                        if (sensitive(field.getName())) { RecordingWriter.quote(json, "<redacted>"); continue; }
                        try {
                            if (!field.isAccessible()) field.setAccessible(true);
                            append(json, field.get(value), depth + 1, seen);
                        } catch (Throwable inaccessible) {
                            RecordingWriter.quote(json, "<inaccessible>");
                        }
                    }
                }
                json.append('}');
                if (count >= MAX_ITEMS) json.append(",\"truncated\":true");
            }
            json.append('}');
        }

        private static boolean sensitive(String name) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            return lower.contains("password") || lower.contains("secret") || lower.contains("token")
                || lower.contains("authorization") || lower.contains("cookie")
                || lower.contains("credential");
        }
    }

    static final class ReplayValues {
        private final List<ReplayValue> values;
        private int cursor;

        private ReplayValues(List<ReplayValue> values) { this.values = values; }

        static ReplayValues load(Path directory) {
            if (directory == null) return new ReplayValues(Collections.<ReplayValue>emptyList());
            Path path = directory.resolve("interactions.jsonl");
            List<ReplayValue> values = new ArrayList<ReplayValue>();
            try {
                for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                    if (!line.contains("\"category\":\"TIME\"")) continue;
                    String source = jsonString(line, "source");
                    String value = jsonString(line, "value");
                    if (source != null && value != null) values.add(new ReplayValue(source, value));
                }
            } catch (IOException exception) {
                System.err.println("[ReDebug] Cannot load replay interactions: " + exception);
            }
            return new ReplayValues(values);
        }

        String next(String source, String fallback) {
            if (cursor >= values.size()) return fallback;
            ReplayValue value = values.get(cursor);
            if (!source.equals(value.source)) return fallback;
            cursor++;
            return value.value;
        }

        private static String jsonString(String json, String name) {
            String marker = "\"" + name + "\":\"";
            int start = json.indexOf(marker);
            if (start < 0) return null;
            start += marker.length();
            StringBuilder value = new StringBuilder();
            boolean escaped = false;
            for (int i = start; i < json.length(); i++) {
                char character = json.charAt(i);
                if (escaped) {
                    if (character == 'n') value.append('\n');
                    else if (character == 'r') value.append('\r');
                    else if (character == 't') value.append('\t');
                    else value.append(character);
                    escaped = false;
                } else if (character == '\\') escaped = true;
                else if (character == '"') return value.toString();
                else value.append(character);
            }
            return null;
        }
    }

    static final class ReplayValue {
        final String source;
        final String value;
        ReplayValue(String source, String value) { this.source = source; this.value = value; }
    }
}
