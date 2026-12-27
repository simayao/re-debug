package com.github.redebug.agent;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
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
import java.util.UUID;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class Recorder {
    enum State { RECORDING, WAITING, WRITING }

    private enum Mode { OFF, NEXT, CONTINUOUS }
    private static Mode mode = Mode.OFF;
    private static long generation;
    // Slots reserved before servlet callbacks and replay I/O, guarded by Recorder.class.
    private static int preparing;
    private static final java.util.concurrent.ConcurrentMap<String, Recording> IN_FLIGHT =
        new java.util.concurrent.ConcurrentHashMap<String, Recording>();
    private static final AtomicLong completedRecordings = new AtomicLong();
    private static final AtomicLong failedRecordings = new AtomicLong();
    private static final AtomicLong bufferedBytes = new AtomicLong();
    private static final AtomicLong skippedAdmissions = new AtomicLong();
    private static final AtomicLong timedOutAdmissions = new AtomicLong();
    private static final java.util.concurrent.atomic.AtomicInteger waitingAdmissions = new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong interruptedAdmissions = new AtomicLong();
    private static final ThreadLocal<Recording> ACTIVE = new ThreadLocal<Recording>();
    private static volatile AgentConfig config;
    private static volatile String lastRecording = "";
    private static volatile Path replaySource;
    private static RequestFilter requestFilter = RequestFilter.ANY;
    private static volatile String lastError = "";
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlineExecutor();
    static final BoundedRecordingWriter WRITER = new BoundedRecordingWriter();
    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { WRITER.shutdown(5000); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }, "redebug-recording-flush"));
    }

    private static ScheduledThreadPoolExecutor deadlineExecutor() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "redebug-async-deadline");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    private Recorder() {}

    static void initialize(AgentConfig agentConfig) {
        config = agentConfig;
    }

    public static int maxBodyBytes() {
        AgentConfig current = config;
        return current == null ? 1024 * 1024 : current.maxBodyBytes;
    }
    static RedactionPolicy redaction() { return config == null ? new RedactionPolicy("") : config.redaction; }
    static boolean redactJdbcParameters() { return config == null || config.redactJdbcParameters; }

    static synchronized boolean armNext() {
        return armNext(RequestFilter.ANY);
    }

    static synchronized boolean armNext(RequestFilter filter) {
        if (mode != Mode.OFF || inFlight() != 0 || !lastError.isEmpty()) return false;
        mode = Mode.NEXT;
        generation++;
        requestFilter = filter;
        replaySource = null;
        lastError = "";
        return true;
    }

    static synchronized boolean armReplay(Path source) {
        if (source == null || !Files.isRegularFile(source.resolve("interactions.jsonl"))) return false;
        if (mode != Mode.OFF || inFlight() != 0 || !lastError.isEmpty()) return false;
        mode = Mode.NEXT;
        generation++;
        requestFilter = RequestFilter.ANY;
        replaySource = source;
        lastError = "";
        return true;
    }

    static synchronized boolean startContinuous(RequestFilter filter) {
        if (mode != Mode.OFF || inFlight() != 0) return false;
        requestFilter = filter;
        replaySource = null;
        lastError = "";
        mode = Mode.CONTINUOUS;
        generation++;
        return true;
    }

    static synchronized void disarm() {
        mode = Mode.OFF;
        generation++;
        lastError = "";
        replaySource = null;
        Recorder.class.notifyAll();
    }

    static synchronized void cancelDebugRequest(String requestId) {
        if (mode == Mode.NEXT && "X-ReDebug-Request-ID".equalsIgnoreCase(requestFilter.header)
                && requestFilter.value.equals(requestId)) disarm();
    }

    static boolean validDebugRequestId(String requestId) {
        return requestId != null && DEBUG_REQUEST_ID.matcher(requestId).matches();
    }

    static synchronized String status() {
        if (mode == Mode.CONTINUOUS) return "continuous";
        if (preparing != 0) return "recording";
        if (mode == Mode.NEXT) return "armed";
        for (Recording recording : IN_FLIGHT.values())
            if (recording.state == State.RECORDING) return "recording";
        for (Recording recording : IN_FLIGHT.values())
            if (recording.state == State.WAITING) return "waiting";
        if (!IN_FLIGHT.isEmpty()) return "writing";
        return lastError.isEmpty() ? "idle" : "failed";
    }

    static String activeDebugRequestIdsJson() {
        StringBuilder json = new StringBuilder("[");
        int count = 0;
        for (Recording recording : IN_FLIGHT.values()) {
            if (recording.debugRequestId.isEmpty()) continue;
            if (count++ > 0) json.append(',');
            json.append('"').append(recording.debugRequestId).append('"');
            if (count == 128) break;
        }
        return json.append(']').toString();
    }

    private static final java.util.regex.Pattern DEBUG_REQUEST_ID =
        java.util.regex.Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    private static String debugRequestId(RequestCapture request) {
        for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
            if ("X-ReDebug-Request-ID".equalsIgnoreCase(header.getKey()) && header.getValue().size() == 1) {
                String id = header.getValue().get(0);
                if (validDebugRequestId(id)) return id;
            }
        }
        return "";
    }

    static long bufferedBytes() { return bufferedBytes.get(); }
    static long skippedAdmissions() { return skippedAdmissions.get(); }
    static long timedOutAdmissions() { return timedOutAdmissions.get(); }
    static int waitingAdmissions() { return waitingAdmissions.get(); }
    static int writerQueueDepth() { return WRITER.queueDepth(); }

    private static boolean reserve(long bytes, AgentConfig settings) {
        long current;
        do {
            current = bufferedBytes.get();
            if (bytes > settings.maxBufferedBytes - current) return false;
        } while (!bufferedBytes.compareAndSet(current, current + bytes));
        return true;
    }

    private static synchronized void stopForResource(String reason) {
        mode = Mode.OFF;
        generation++;
        lastError = reason;
        Recorder.class.notifyAll();
    }

    static String lastRecording() { return lastRecording; }
    static synchronized int inFlight() { return preparing + IN_FLIGHT.size(); }
    static long completedRecordings() { return completedRecordings.get(); }
    static long failedRecordings() { return failedRecordings.get(); }
    static long interruptedAdmissions() { return interruptedAdmissions.get(); }

    public static RequestScope beginRequest(Object request) {
        return acquire(request, null);
    }

    private static boolean awaitCapacity() {
        long expectedGeneration = generation;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.admissionWaitMillis);
        boolean waiting = false;
        try {
            while (generation == expectedGeneration && mode == Mode.CONTINUOUS
                    && inFlight() >= config.maxConcurrentRecordings) {
                if (config.admissionPolicy == AgentConfig.AdmissionPolicy.SKIP) {
                    skippedAdmissions.incrementAndGet();
                    return false;
                }
                if (!waiting) { waiting = true; waitingAdmissions.incrementAndGet(); }
                long remaining = deadline - System.nanoTime();
                if (config.admissionWaitMillis != 0 && remaining <= 0) {
                    timedOutAdmissions.incrementAndGet();
                    return false;
                }
                try {
                    if (config.admissionWaitMillis == 0) Recorder.class.wait();
                    else TimeUnit.NANOSECONDS.timedWait(Recorder.class, remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    interruptedAdmissions.incrementAndGet();
                    return false;
                }
            }
            return mode != Mode.OFF && generation == expectedGeneration;
        } finally { if (waiting) waitingAdmissions.decrementAndGet(); }
    }

    public static RequestScope begin(RequestCapture request) {
        return acquire(null, request);
    }

    private static RequestScope acquire(Object raw, RequestCapture capture) {
        final long expected;
        final RequestFilter filter;
        synchronized (Recorder.class) {
            if (mode == Mode.OFF || ACTIVE.get() != null) return RequestScope.ignored();
            expected = generation;
            filter = requestFilter;
        }
        if (capture == null && !filter.matches(raw)) return RequestScope.ignored();

        final AgentConfig settings;
        final Path source;
        final int bodyLimit;
        final long baseBytes;
        synchronized (Recorder.class) {
            if (generation != expected || !awaitCapacity()) return RequestScope.ignored();
            settings = config;
            bodyLimit = (int) Math.min(settings.maxBodyBytes, settings.maxRecordingBytes / 4);
            baseBytes = 2L * bodyLimit + 512L * 1024;
            if (!reserve(baseBytes, settings)) {
                skippedAdmissions.incrementAndGet();
                stopForResource("maxBufferedBytes: recording buffer budget exhausted");
                return RequestScope.ignored();
            }
            preparing++;
            source = replaySource;
            replaySource = null;
            if (mode == Mode.NEXT) mode = Mode.OFF;
        }
        Recording recording;
        try {
            if (capture == null) capture = RequestCapture.wrap(raw, bodyLimit);
            recording = new Recording(capture, settings, ReplayValues.load(source));
            recording.bufferedBytes = baseBytes;
        } catch (Throwable failure) {
            synchronized (Recorder.class) {
                preparing--;
                bufferedBytes.addAndGet(-baseBytes);
                Recorder.class.notifyAll();
            }
            throw failure;
        }
        synchronized (Recorder.class) {
            preparing--;
            IN_FLIGHT.put(recording.id, recording);
        }
        ACTIVE.set(recording);
        return new RequestScope(recording);
    }

    public static void finish(RequestScope scope, Object response, Throwable failure) {
        if (scope == null || scope.recording == null) return;
        Recording recording = scope.recording;
        try {
            synchronized (recording) {
                if (recording.requestFinished) return;
                recording.finish(responseStatus(response), failure);
                recording.requestFinished = true;
                recording.state = State.WAITING;
                if (recording.pendingAsync.get() != 0L) {
                    recording.deadline = DEADLINES.schedule(() -> expireAsync(recording),
                        recording.config.asyncWaitMillis, TimeUnit.MILLISECONDS);
                }
            }
            persistWhenComplete(recording);
        } finally {
            if (ACTIVE.get() == recording) ACTIVE.remove();
            recording.callStacks.remove();
            recording.lastSnapshots.remove();
        }
    }

    static String lastError() { return lastError; }

    static long pendingAsync() {
        long pending = 0L;
        for (Recording recording : IN_FLIGHT.values()) pending += recording.pendingAsync.get();
        return pending;
    }

    public static MethodScope methodEnter(String className, String methodName, String descriptor) {
        return methodEnter(className, methodName, descriptor, null, null);
    }

    public static MethodScope methodEnter(String className, String methodName, String descriptor,
                                          Object receiver, Object[] arguments) {
        Recording recording = ACTIVE.get();
        if (recording == null || recording.closed) return null;
        return recording.enter(className, methodName, descriptor, receiver, arguments);
    }

    static String outgoingTraceparent() {
        Recording recording = ACTIVE.get();
        return recording == null || recording.closed || recording.httpTrace == null ? null : recording.httpTrace.outgoing();
    }

    public static boolean isActive() {
        Recording recording = ACTIVE.get();
        return recording != null && !recording.closed;
    }

    public static boolean isTracing() {
        Recording recording = ACTIVE.get();
        return recording != null && !recording.closed && !recording.budgetExhausted;
    }

    public static boolean isCapturing(MethodScope scope) {
        return scope != null && !scope.recording.closed && !scope.recording.budgetExhausted;
    }

    /** Called by injected line hooks before allocating arrays or boxing local variables. */
    public static boolean mayCaptureLine(MethodScope scope, int line) {
        return isCapturing(scope) && SnapshotProbe.mayMatch(scope.className, scope.methodName, line);
    }

    /** Reserve a sampled line before injected code allocates names, values and boxed locals. */
    public static boolean shouldCaptureSampledLine(MethodScope scope, int line) {
        if (!mayCaptureLine(scope, line) || !scope.recording.config.captureLines) return false;
        if (line < 0 || scope.recording.config.lineSnapshotInterval == 1) return true;
        return scope.recording.sampleLine(scope);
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

    /** Called only after shouldCaptureSampledLine accepted this visit. */
    public static void lineSampled(MethodScope scope, int line, String[] names, Object[] values) {
        if (scope == null || scope.recording == null) return;
        scope.recording.snapshotSampled(scope, line, names, values);
    }

    public static AsyncToken captureAsync() {
        Recording recording = ACTIVE.get();
        if (recording == null) return null;
        synchronized (recording) {
            if (recording.closed) return null;
            if (recording.tokens.size() >= recording.config.maxAsyncTasks) {
                recording.asyncDropped++;
                recording.truncate("maxAsyncTasks");
                return null;
            }
            Deque<Long> stack = recording.callStacks.get();
            AsyncToken token = new AsyncToken(recording, stack.isEmpty() ? 0L : stack.peekLast().longValue());
            recording.tokens.add(token);
            recording.pendingAsync.incrementAndGet();
            return token;
        }
    }

    public static AsyncScope resumeAsync(AsyncToken token) {
        Recording previous = ACTIVE.get();
        Recording recording = token == null ? null : token.start();
        if (recording == null) {
            ACTIVE.remove();
            return new AsyncScope(previous, null, null, null, null);
        }
        synchronized (recording) {
            if (recording.closed) {
                ACTIVE.remove();
                return new AsyncScope(previous, null, null, null, null);
            }
            Deque<Long> stack = recording.callStacks.get();
            Deque<Long> savedStack = new ArrayDeque<Long>(stack);
            Long savedSnapshot = recording.lastSnapshots.get();
            stack.clear();
            if (token.parentCallId != 0L) stack.addLast(Long.valueOf(token.parentCallId));
            recording.lastSnapshots.remove();
            ACTIVE.set(recording);
            return new AsyncScope(previous, recording, savedStack, savedSnapshot, token);
        }
    }

    public static void closeAsync(AsyncScope scope) {
        if (scope == null || !scope.completed.compareAndSet(false, true)) return;
        try {
            if (scope.resumed != null) {
                if (scope.previous == scope.resumed) {
                    scope.resumed.callStacks.set(scope.savedStack);
                    if (scope.savedSnapshot == null) scope.resumed.lastSnapshots.remove();
                    else scope.resumed.lastSnapshots.set(scope.savedSnapshot);
                } else {
                    scope.resumed.callStacks.remove();
                    scope.resumed.lastSnapshots.remove();
                }
            }
        } finally {
            if (scope.previous == null) ACTIVE.remove(); else ACTIVE.set(scope.previous);
            if (scope.token != null) settleAsync(scope.token, "completed", false);
        }
    }

    public static void rejectAsync(AsyncToken token) { settleAsync(token, "rejected", true); }
    public static void cancelAsync(AsyncToken token) { settleAsync(token, "cancelled", true); }

    private static void settleAsync(AsyncToken token, String outcome, boolean onlyPending) {
        if (token == null) return;
        Recording recording;
        synchronized (token) {
            recording = token.recording.get();
            if (recording == null) return;
            synchronized (recording) {
                if (recording.closed || !recording.tokens.contains(token)) return;
                if ("rejected".equals(outcome) && !token.rejectionReported) {
                    token.rejectionReported = true;
                    recording.asyncRejected++;
                } else if ("cancelled".equals(outcome) && !token.cancellationReported) {
                    token.cancellationReported = true;
                    recording.asyncCancelled++;
                }
                // Cancelling a running Future does not prove that its body has stopped.
                if (onlyPending && token.started) return;
                token.recording.set(null);
                recording.tokens.remove(token);
                recording.pendingAsync.decrementAndGet();
            }
        }
        persistWhenComplete(recording);
    }

    private static void expireAsync(Recording recording) {
        synchronized (recording) {
            if (recording.closed || recording.pendingAsync.get() == 0L) return;
            recording.asyncTimedOut = recording.tokens.size();
            for (AsyncToken token : recording.tokens) token.recording.set(null);
            recording.tokens.clear();
            recording.pendingAsync.set(0L);
            recording.truncate("asyncTimeout");
            // Closing while holding the recording monitor prevents late events entering the artifact.
            recording.closed = true;
        }
        persistWhenComplete(recording);
    }

    private static void persistWhenComplete(Recording recording) {
        if (!recording.requestFinished || recording.pendingAsync.get() != 0L) return;
        synchronized (recording) {
            if (recording.written || recording.pendingAsync.get() != 0L) return;
            recording.closed = true;
            recording.written = true;
            recording.request = recording.request.freeze((int) Math.min(recording.config.maxBodyBytes,
                recording.config.maxRecordingBytes / 4));
            if (recording.request.bodyTruncated()) recording.truncate("requestBody");
            if (recording.deadline != null) recording.deadline.cancel(false);
            recording.state = State.WRITING;
        }
        if (!WRITER.submit(() -> persist(recording))) {
            releasePayload(recording);
            persistenceFailed(recording, new IOException("Recording writer queue is full or stopped"));
        }
    }

    private static void persist(Recording recording) {
        try {
            Path published = RecordingWriter.write(recording);
            lastRecording = published.toString();
            releasePayload(recording);
            completedRecordings.incrementAndGet();
            releaseSlot(recording);
        } catch (Throwable failure) {
            releasePayload(recording);
            persistenceFailed(recording, failure);
        }
    }

    private static void persistenceFailed(Recording recording, Throwable failure) {
        lastError = failure.toString();
        failedRecordings.incrementAndGet();
        synchronized (Recorder.class) {
            mode = Mode.OFF;
            generation++;
            replaySource = null;
            releaseSlot(recording);
        }
        System.err.println("[ReDebug] Cannot persist recording: " + failure);
    }

    private static synchronized void releaseSlot(Recording recording) {
        IN_FLIGHT.remove(recording.id, recording);
        Recorder.class.notifyAll();
    }

    private static void releasePayload(Recording recording) {
        synchronized (recording) {
            bufferedBytes.addAndGet(-recording.bufferedBytes);
            recording.bufferedBytes = 0;
            recording.events.clear();
            recording.snapshots.clear();
            recording.interactions.clear();
            recording.request = null;
            recording.failureDetails = null;
            recording.failureType = "";
            recording.failureMessage = "";
            recording.replayValues = ReplayValues.load(null);
        }
    }

    static String timeValue(String source, String actualValue) {
        Recording recording = ACTIVE.get();
        if (recording == null || recording.closed) return actualValue;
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

        public Object wrappedRequest(Object original) {
            return recording == null ? original : recording.request.wrappedRequest();
        }

        public void publishBrowserRecordingId(Object response) {
            if (recording == null || response == null || !Boolean.getBoolean("redebug.browser.recordingHeader")) return;
            try {
                Class<?> api = servletResponseType(response);
                if (!Boolean.TRUE.equals(api.getMethod("isCommitted").invoke(response))) {
                    Method setHeader = api.getMethod("setHeader", String.class, String.class);
                    // Browsers hide custom headers from cross-origin DevTools/fetch unless they are exposed.
                    setHeader.invoke(response, "Access-Control-Expose-Headers", exposedHeaders(response, setHeader));
                    setHeader.invoke(response, "X-ReDebug-Recording-ID", recording.id);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // The recording is still available if the container cannot set a response header.
            }
        }

        private static String exposedHeaders(Object response, Method setHeader) throws ReflectiveOperationException {
            // The application may already expose its own headers before this advice runs.
            Method getHeader = response.getClass().getMethod("getHeader", String.class);
            Object existing = getHeader.invoke(response, "Access-Control-Expose-Headers");
            String previous = existing instanceof String && !((String) existing).trim().isEmpty()
                ? (String) existing : "X-ReDebug-Request-ID";
            return previous.toLowerCase(java.util.Locale.ROOT).contains("x-redebug-recording-id")
                ? previous : previous + ", X-ReDebug-Recording-ID";
        }

        private static Class<?> servletResponseType(Object response) {
            Class<?> implementation = response.getClass();
            ClassLoader loader = implementation.getClassLoader();
            for (String namespace : new String[]{"jakarta", "javax"}) {
                try {
                    Class<?> api = Class.forName(namespace + ".servlet.http.HttpServletResponse", false, loader);
                    if (api.isInstance(response)) return api;
                } catch (ClassNotFoundException ignored) {
                    // The application may provide only one Servlet namespace.
                }
            }
            return implementation;
        }

        static RequestScope ignored() {
            return new RequestScope(null);
        }
    }

    public static final class AsyncToken {
        private final AtomicReference<Recording> recording;
        private final long parentCallId;
        private boolean started;
        private boolean cancellationReported;
        private boolean rejectionReported;

        private AsyncToken(Recording recording, long parentCallId) {
            this.recording = new AtomicReference<Recording>(recording);
            this.parentCallId = parentCallId;
        }

        private synchronized Recording start() {
            if (started) return null;
            started = true;
            return recording.get();
        }
    }

    public static final class AsyncScope {
        private final Recording previous;
        private final Recording resumed;
        private final Deque<Long> savedStack;
        private final Long savedSnapshot;
        private final AsyncToken token;
        private final AtomicBoolean completed = new AtomicBoolean();

        private AsyncScope(Recording previous, Recording resumed, Deque<Long> savedStack,
                           Long savedSnapshot, AsyncToken token) {
            this.previous = previous; this.resumed = resumed;
            this.savedStack = savedStack; this.savedSnapshot = savedSnapshot; this.token = token;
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
        private long lineVisits;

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

    }

    static final class Recording {
        final String id = UUID.randomUUID().toString();
        final long startedEpochMillis = System.currentTimeMillis();
        final long startedNanos = System.nanoTime();
        RequestCapture request;
        final AgentConfig config;
        final HttpTraceContext httpTrace;
        final List<String> events = new ArrayList<String>();
        final List<String> snapshots = new ArrayList<String>();
        final List<String> interactions = new ArrayList<String>();
        ReplayValues replayValues;
        final AtomicLong sequence = new AtomicLong();
        final AtomicLong pendingAsync = new AtomicLong();
        volatile boolean requestFinished;
        boolean written;
        volatile boolean closed;
        ScheduledFuture<?> deadline;
        final Set<AsyncToken> tokens = new LinkedHashSet<AsyncToken>();
        long asyncRejected;
        long asyncCancelled;
        long asyncTimedOut;
        long asyncDropped;
        final ThreadLocal<Deque<Long>> callStacks = new ThreadLocal<Deque<Long>>() {
            @Override protected Deque<Long> initialValue() { return new ArrayDeque<Long>(); }
        };
        final ThreadLocal<Long> lastSnapshots = new ThreadLocal<Long>();
        boolean overflow;
        String truncationReason = "";
        long encodedBytes;
        long bufferedBytes;
        int capturedEvents;
        volatile boolean budgetExhausted;
        // Reserve bounded request body separately and 256 KiB for request metadata and failure details.
        long eventByteLimit() {
            return config.maxRecordingBytes - Math.min(config.maxBodyBytes, config.maxRecordingBytes / 4) - 256 * 1024;
        }

        boolean admit(String json) {
            if (!canCapture()) return false;
            long bytes = json.getBytes(StandardCharsets.UTF_8).length + 1L;
            if (bytes > eventByteLimit() - encodedBytes) {
                budgetExhausted = true;
                truncate("maxRecordingBytes");
                return false;
            }
            long retained = json.length() * 2L + 64;
            if (!reserve(retained, config)) {
                budgetExhausted = true;
                truncate("maxBufferedBytes");
                stopForResource("maxBufferedBytes: recording buffer budget exhausted");
                return false;
            }
            bufferedBytes += retained;
            capturedEvents++;
            encodedBytes += bytes;
            return true;
        }

        boolean canCapture() {
            if (closed || budgetExhausted) return false;
            if (capturedEvents >= config.maxEvents) {
                budgetExhausted = true;
                truncate("maxEvents");
                return false;
            }
            return true;
        }
        long durationNanos;
        int responseStatus = -1;
        int dispatchResponseStatus = -1;
        String failureType = "";
        String failureMessage = "";
        String failureDetails;

        volatile State state = State.RECORDING;
        final String debugRequestId;

        Recording(RequestCapture request, AgentConfig config, ReplayValues replayValues) {
            this.request = request;
            this.debugRequestId = debugRequestId(request);
            this.config = config;
            this.replayValues = replayValues;
            this.httpTrace = config.propagateHttpTrace ? HttpTraceContext.create(request.headers()) : null;
            if (request.metadataTruncated()) truncate("requestMetadata");
        }

        synchronized MethodScope enter(String className, String methodName, String descriptor,
                          Object receiver, Object[] arguments) {
            if (!canCapture()) return null;
            Deque<Long> callStack = callStacks.get();
            int currentDepth = callStack.size();
            long now = System.nanoTime();
            long callId = sequence.incrementAndGet();
            long parentCallId = callStack.isEmpty() ? 0L : callStack.peekLast().longValue();
            callStack.addLast(callId);
            String event = RecordingWriter.toJson(TraceEvent.enter(callId, now - startedNanos, currentDepth,
                callId, parentCallId, className, methodName, descriptor, stack(config)));
            if (!admit(event)) { callStack.removeLast(); return null; }
            events.add(event);
            MethodScope scope = new MethodScope(this, now, currentDepth, callId, parentCallId,
                className, methodName, descriptor);
            if (!config.captureLines || !canCapture() || !SnapshotProbe.mayMatch(className, methodName, -1)) return scope;
            int offset = receiver == null ? 0 : 1;
            int count = arguments == null ? 0 : arguments.length;
            String[] names = new String[offset + count];
            Object[] values = offset == 0 ? arguments : new Object[offset + count];
            if (receiver != null) {
                names[0] = "this";
                values[0] = receiver;
                if (count > 0) System.arraycopy(arguments, 0, values, offset, count);
            }
            for (int i = 0; i < count; i++) names[offset + i] = "arg" + i;
            writeSnapshot(scope, -1, names, values);
            return scope;
        }

        synchronized void exit(MethodScope scope, Object returnValue, Throwable throwable) {
            Deque<Long> callStack = callStacks.get();
            if (!callStack.isEmpty() && callStack.peekLast().longValue() == scope.callId) {
                callStack.removeLast();
            }
            if (!canCapture()) return;
            long now = System.nanoTime();
            String event = RecordingWriter.toJson(TraceEvent.exit(sequence.incrementAndGet(), now - startedNanos,
                scope.depth, scope.callId, scope.parentCallId, scope.className, scope.methodName,
                scope.descriptor, now - scope.startedNanos, returnValue, throwable));
            if (admit(event)) events.add(event);
        }

        synchronized void snapshot(MethodScope scope, int line, String[] names, Object[] values) {
            if (!canCapture()) return;
            if (!config.captureLines || (line >= 0 && scope.lineVisits++ % config.lineSnapshotInterval != 0)) return;
            writeSnapshot(scope, line, names, values);
        }

        synchronized boolean sampleLine(MethodScope scope) {
            return canCapture() && config.captureLines && scope.lineVisits++ % config.lineSnapshotInterval == 0;
        }

        synchronized void snapshotSampled(MethodScope scope, int line, String[] names, Object[] values) {
            if (!canCapture() || !config.captureLines) return;
            writeSnapshot(scope, line, names, values);
        }

        private void writeSnapshot(MethodScope scope, int line, String[] names, Object[] values) {
            if (!SnapshotProbe.allow(scope.className, scope.methodName, line)) return;
            long snapshotId = sequence.incrementAndGet();
            String event = RecordingWriter.snapshotJson(new SnapshotEvent(snapshotId, scope.callId, line,
                System.nanoTime() - startedNanos, new ArrayList<Long>(callStacks.get()), names, values));
            if (admit(event)) {
                snapshots.add(event);
                lastSnapshots.set(Long.valueOf(snapshotId));
            }
        }

        void finish(int status, Throwable throwable) {
            durationNanos = System.nanoTime() - startedNanos;
            dispatchResponseStatus = status;
            // The servlet container can still replace this status after an exception escapes dispatch.
            responseStatus = throwable == null ? status : -1;
            if (throwable != null) {
                failureType = throwable.getClass().getName();
                failureMessage = limit(throwable.getMessage());
                failureDetails = RecordingWriter.failureSummary(throwable);
            }
            if (request.bodyTruncated() || request.body().length > Math.min(config.maxBodyBytes, config.maxRecordingBytes / 4)) truncate("requestBody");
            if (throwable != null && (throwable.getStackTrace().length > 64
                || (throwable.getMessage() != null && throwable.getMessage().length() > 4096))) truncate("failureDetails");
        }

        synchronized void interaction(String kind, Map<String, String> fields) {
            if (!canCapture()) return;
            if (fields.size() > 100) truncate("interactionFields");
            int inspected = 0;
            for (Map.Entry<String, String> field : fields.entrySet()) {
                if (inspected++ >= 100) break;
                if ((field.getKey() != null && field.getKey().length() > 4096)
                    || (field.getValue() != null && field.getValue().length() > 4096)) {
                    truncate("interactionFields"); break;
                }
            }
            Deque<Long> stack = callStacks.get();
            long callId = stack.isEmpty() ? 0L : stack.peekLast().longValue();
            Long snapshot = lastSnapshots.get();
            String event = RecordingWriter.interactionJson(sequence.incrementAndGet(),
                System.nanoTime() - startedNanos, callId, snapshot == null ? 0L : snapshot.longValue(), kind, fields);
            if (admit(event)) interactions.add(event);
        }

        void truncate(String reason) {
            overflow = true;
            if (truncationReason.isEmpty()) truncationReason = reason;
            else if (!truncationReason.contains(reason)) truncationReason += "," + reason;
        }

        private static List<String> stack(AgentConfig config) {
            if (config.stackMode != AgentConfig.StackMode.FULL) return null;
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            if (config.projectOnly) return config.projectClasses.filterStack(stack);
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
        final String returnValue;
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
            this.threadName = limit(thread.getName());
            this.depth = depth;
            this.callId = callId;
            this.parentCallId = parentCallId;
            this.className = className;
            this.methodName = methodName;
            this.descriptor = descriptor;
            this.failureType = failure == null ? "" : failure.getClass().getName();
            this.failureMessage = failure == null || failure.getMessage() == null ? "" : limit(failure.getMessage());
            this.returnValue = returnValue == null ? null : CapturedValueSnapshot.capture(returnValue);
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
        final String[] values;

        SnapshotEvent(long snapshotId, long callId, int line, long offsetNanos,
                      List<Long> stack, String[] names, Object[] values) {
            this.snapshotId = snapshotId;
            this.callId = callId;
            this.line = line;
            this.offsetNanos = offsetNanos;
            this.stack = stack;
            int count = Math.min(100, Math.min(names == null ? 0 : names.length, values == null ? 0 : values.length));
            boolean variablesTruncated = names != null && values != null && Math.min(names.length, values.length) > count;
            this.names = new String[count + (variablesTruncated ? 1 : 0)];
            this.values = new String[this.names.length];
            int remaining = 256 * 1024;
            for (int i = 0; i < count; i++) {
                this.names[i] = names[i] == null ? "?" : names[i].substring(0, Math.min(256, names[i].length()));
                this.values[i] = redaction().sensitive(this.names[i]) ? "\"<redacted>\"" : remaining < 64 ? "{\"truncated\":true}"
                    : CapturedValueSnapshot.capture(values[i], remaining / 3);
                remaining -= this.values[i].getBytes(StandardCharsets.UTF_8).length;
            }
            if (variablesTruncated) {
                this.names[count] = "<remaining variables>";
                this.values[count] = "{\"type\":\"<capture limit>\",\"truncated\":true}";
            }
        }
    }

    static final class RecordingWriter {
        private RecordingWriter() {}

        static Path write(Recording recording) throws IOException {
            Files.createDirectories(recording.config.outputDirectory);
            if (Files.getFileStore(recording.config.outputDirectory).getUsableSpace() < recording.config.minFreeDiskBytes) {
                RecordingRetention.clean(recording.config, null);
                if (Files.getFileStore(recording.config.outputDirectory).getUsableSpace() < recording.config.minFreeDiskBytes)
                    throw new IOException("minFreeDiskBytes: insufficient recording disk space");
            }
            String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date(recording.startedEpochMillis));
            String directoryName = timestamp + "-" + recording.id.substring(0, 8);
            Path temporary = recording.config.outputDirectory.resolve("." + directoryName + ".tmp");
            Path destination = recording.config.outputDirectory.resolve(directoryName);
            Files.createDirectories(temporary);

            try {
                writeManifest(temporary.resolve("recording.json"), recording);
                writeMetadata(temporary.resolve("metadata.properties"), recording);
                writeHeaders(temporary.resolve("request-headers.properties"), recording.request.headers());
                if (recording.config.sourceIndex.length > 0) Files.write(temporary.resolve("source-files.properties"), recording.config.sourceIndex);
                byte[] body = recording.request.body();
                int bodyLimit = (int) Math.min(recording.config.maxBodyBytes, recording.config.maxRecordingBytes / 4);
                Files.write(temporary.resolve("request-body.bin"), java.util.Arrays.copyOf(body, Math.min(body.length, bodyLimit)));
                writeLines(temporary.resolve("calls.jsonl"), recording.events);
                writeLines(temporary.resolve("snapshots.jsonl"), recording.snapshots);
                writeLines(temporary.resolve("interactions.jsonl"), recording.interactions);
                if (recording.failureDetails != null) Files.write(temporary.resolve("failure.txt"), recording.failureDetails.getBytes(StandardCharsets.UTF_8));

                long totalBytes = 0;
                try (java.util.stream.Stream<Path> files = Files.list(temporary)) {
                    for (Path file : (Iterable<Path>) files::iterator) totalBytes += Files.size(file);
                }
                if (totalBytes > recording.config.maxRecordingBytes) throw new IOException("Recording exceeds maxRecordingBytes");
                return RecordingRetention.publish(recording.config, temporary, destination);
            } catch (IOException | RuntimeException failure) {
                try (java.util.stream.Stream<Path> files = Files.list(temporary)) {
                    for (Path file : (Iterable<Path>) files::iterator) Files.deleteIfExists(file);
                } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                try { Files.deleteIfExists(temporary); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        static String correlationId(Map<String, List<String>> headers) {
            for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                if ("traceparent".equalsIgnoreCase(header.getKey())) {
                    if (header.getValue().size() != 1) continue;
                    String value = header.getValue().get(0);
                    if (value.matches("[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
                        && !value.startsWith("ff-") && !value.substring(3, 35).equals("00000000000000000000000000000000")
                        && !value.substring(36, 52).equals("0000000000000000")) return value.substring(3, 35);
                }
            }
            for (String name : new String[]{"X-Correlation-ID", "X-Request-ID"})
                for (Map.Entry<String, List<String>> header : headers.entrySet())
                    if (name.equalsIgnoreCase(header.getKey()) && header.getValue().size() == 1
                        && header.getValue().get(0).matches("[A-Za-z0-9._:-]{1,128}")) return header.getValue().get(0);
            return "";
        }

        private static void writeManifest(Path path, Recording recording) throws IOException {
            StringBuilder json = new StringBuilder(512).append('{');
            append(json, "schemaVersion", 2).append(',');
            append(json, "agentVersion", ReDebugAgent.version()).append(',');
            json.append("\"service\":{");
            append(json, "name", recording.config.runName).append(',');
            append(json, "module", recording.config.moduleName).append(',');
            append(json, "mainClass", recording.config.mainClass).append(',');
            append(json, "processId", ControlServer.processId()).append(',');
            append(json, "instanceId", recording.config.instanceId).append("},");
            append(json, "correlationId", recording.httpTrace == null ? correlationId(recording.request.headers()) : recording.httpTrace.traceId).append(',');
            if (!recording.debugRequestId.isEmpty()) append(json, "debugRequestId", recording.debugRequestId).append(',');
            if (recording.httpTrace != null) {
                json.append("\"httpTrace\":{");
                append(json, "traceId", recording.httpTrace.traceId).append(',');
                append(json, "spanId", recording.httpTrace.spanId).append(',');
                append(json, "parentSpanId", recording.httpTrace.parentSpanId).append("},");
            }
            append(json, "id", recording.id).append(',');
            append(json, "startedAt", Instant.ofEpochMilli(recording.startedEpochMillis).toString()).append(',');
            append(json, "durationNanos", recording.durationNanos).append(',');
            json.append("\"request\":{");
            append(json, "method", recording.request.method()).append(',');
            append(json, "url", recording.request.url()).append(',');
            json.append("\"redacted\":").append(recording.request.redacted()).append(',');
            json.append("\"bodyTruncated\":").append(recording.request.bodyTruncated()).append(',');
            json.append("\"metadataTruncated\":").append(recording.request.metadataTruncated()).append("},");
            json.append("\"response\":{");
            append(json, "status", recording.responseStatus);
            if (recording.responseStatus < 0 && recording.dispatchResponseStatus >= 0) {
                json.append(',');
                append(json, "dispatchStatus", recording.dispatchResponseStatus);
            }
            json.append("},");
            json.append("\"counts\":{");
            append(json, "calls", recording.events.size()).append(',');
            append(json, "snapshots", recording.snapshots.size()).append(',');
            append(json, "interactions", recording.interactions.size()).append("},");
            append(json, "encodedEventBytes", recording.encodedBytes).append(',');
            append(json, "capturedEvents", recording.capturedEvents).append(',');
            json.append("\"truncated\":").append(recording.overflow).append(',');
            append(json, "truncationReason", recording.truncationReason).append(',');
            json.append("\"instrumentation\":").append(PerformanceDiagnostics.json()).append(',');
            json.append("\"agentConfig\":{");
            append(json, "maxEvents", recording.config.maxEvents).append(',');
            append(json, "maxRecordingBytes", recording.config.maxRecordingBytes).append(',');
            append(json, "stackMode", recording.config.stackMode.name().toLowerCase()).append(',');
            append(json, "asyncWaitMillis", recording.config.asyncWaitMillis).append(',');
            append(json, "maxAsyncTasks", recording.config.maxAsyncTasks).append("},");
            json.append("\"async\":{");
            append(json, "rejected", recording.asyncRejected).append(',');
            append(json, "cancelled", recording.asyncCancelled).append(',');
            append(json, "timedOut", recording.asyncTimedOut).append(',');
            append(json, "dropped", recording.asyncDropped).append("},");
            json.append("\"files\":{\"calls\":\"calls.jsonl\",\"snapshots\":\"snapshots.jsonl\",\"interactions\":\"interactions.jsonl\"}");
            json.append('}');
            Files.write(path, Collections.singletonList(json.toString()), StandardCharsets.UTF_8);
        }

        private static void writeMetadata(Path path, Recording recording) throws IOException {
            Properties properties = new Properties();
            properties.setProperty("schema.version", "1");
            properties.setProperty("agent.version", ReDebugAgent.version());
            properties.setProperty("service.name", recording.config.runName);
            properties.setProperty("service.module", recording.config.moduleName);
            properties.setProperty("service.main.class", recording.config.mainClass);
            properties.setProperty("service.process.id", ControlServer.processId());
            properties.setProperty("service.instance.id", recording.config.instanceId);
            properties.setProperty("id", recording.id);
            properties.setProperty("started.at", Instant.ofEpochMilli(recording.startedEpochMillis).toString());
            properties.setProperty("duration.nanos", Long.toString(recording.durationNanos));
            properties.setProperty("request.metadata.truncated", Boolean.toString(recording.request.metadataTruncated()));
            properties.setProperty("request.method", recording.request.method());
            properties.setProperty("request.redacted", Boolean.toString(recording.request.redacted()));
            properties.setProperty("request.url", recording.request.url());
            properties.setProperty("request.body.truncated", Boolean.toString(recording.request.bodyTruncated() || recording.request.body().length > Math.min(recording.config.maxBodyBytes, recording.config.maxRecordingBytes / 4)));
            properties.setProperty("response.status", Integer.toString(recording.responseStatus));
            properties.setProperty("trace.events", Integer.toString(recording.events.size()));
            properties.setProperty("trace.truncated", Boolean.toString(recording.overflow));
            properties.setProperty("trace.truncation.reason", recording.truncationReason);
            properties.setProperty("async.rejected", Long.toString(recording.asyncRejected));
            properties.setProperty("async.cancelled", Long.toString(recording.asyncCancelled));
            properties.setProperty("async.timed.out", Long.toString(recording.asyncTimedOut));
            properties.setProperty("async.dropped", Long.toString(recording.asyncDropped));
            properties.setProperty("trace.stack.mode", recording.config.stackMode.name().toLowerCase());
            properties.setProperty("interaction.events", Integer.toString(recording.interactions.size()));
            if (recording.failureDetails != null) {
                properties.setProperty("failure.type", recording.failureType);
                properties.setProperty("failure.message", recording.failureMessage);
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

        private static void writeLines(Path path, List<String> lines) throws IOException {
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                for (String line : lines) {
                    writer.write(line);
                    writer.write('\n');
                }
            }
        }

        static String snapshotJson(SnapshotEvent event) {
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
                json.append(event.values[i]);
                json.append('}');
            }
            json.append("]}");
            return json.toString();
        }

        static String interactionJson(long sequence, long offsetNanos, long callId, long snapshotId, String kind,
                                      Map<String, String> fields) {
            StringBuilder json = new StringBuilder(256).append('{');
            append(json, "sequence", sequence).append(',');
            append(json, "offsetNanos", offsetNanos).append(',');
            append(json, "callId", callId).append(',');
            append(json, "snapshotId", snapshotId).append(',');
            append(json, "category", kind);
            int fieldCount = 0;
            for (Map.Entry<String, String> field : fields.entrySet()) {
                if (fieldCount++ >= 100) break;
                json.append(',');
                String name = field.getKey();
                if (name.startsWith("parameter.")) name = name.substring("parameter.".length());
                append(json, limit(name), limit(field.getValue()));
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
                json.append(event.returnValue);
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

        static String failureSummary(Throwable failure) {
            StringBuilder buffer = new StringBuilder();
            buffer.append(failure.getClass().getName()).append(": ").append(limit(failure.getMessage())).append('\n');
            StackTraceElement[] frames = failure.getStackTrace();
            for (int i = 0; i < Math.min(64, frames.length) && buffer.length() < 16384; i++) {
                buffer.append("\tat ").append(limit(frames[i].toString())).append('\n');
            }
            if (frames.length > 64 || buffer.length() >= 16384) buffer.append("<truncated>\n");
            return buffer.toString();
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
