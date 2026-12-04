package com.github.redebug.agent;

import com.google.gson.JsonObject;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Runtime filter over already instrumented snapshots; call events remain unaffected. */
final class SnapshotProbe {
    private static volatile SnapshotProbe current;
    private static final Object LIFECYCLE = new Object();
    private static final ScheduledThreadPoolExecutor CLEANUP = createCleanupExecutor();
    private static ScheduledThreadPoolExecutor createCleanupExecutor() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "redebug-probe-cleanup"); thread.setDaemon(true); return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
    private final String owner, method;
    private final int line;
    private final long limit, deadlineNanos;
    private final AtomicLong hits = new AtomicLong();
    private final boolean managed;
    private final AtomicBoolean cleanupQueued = new AtomicBoolean();
    private volatile String cleanupState = "unmanaged", cleanupError = "";
    private volatile ScheduledFuture<?> expiration;

    private SnapshotProbe(String owner, String method, int line, long limit, long seconds, boolean managed) {
        this.owner = owner; this.method = method; this.line = line; this.limit = limit; this.managed = managed;
        this.deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    }
    static void install(String owner, String method, int line, long limit, long seconds) {
        validate(owner, method, line, limit, seconds);
        synchronized (LIFECYCLE) { cancelExpiration(current); current = new SnapshotProbe(owner, method, line, limit, seconds, false); }
    }
    static void installManaged(String owner, String method, int line, long limit, long seconds) throws java.io.IOException {
        validate(owner, method, line, limit, seconds);
        synchronized (LIFECYCLE) {
            InstrumentationPreparation.setDynamicProbe(owner, method);
            SnapshotProbe probe = new SnapshotProbe(owner, method, line, limit, seconds, true);
            probe.cleanupState = "scheduled";
            probe.expiration = CLEANUP.schedule(() -> requestCleanup(probe), seconds, TimeUnit.SECONDS);
            cancelExpiration(current);
            current = probe;
        }
    }
    static void clearManaged() throws java.io.IOException {
        synchronized (LIFECYCLE) {
            InstrumentationPreparation.setDynamicProbe(null, null);
            cancelExpiration(current); current = null;
        }
    }
    private static void cancelExpiration(SnapshotProbe probe) {
        if (probe != null && probe.expiration != null) probe.expiration.cancel(false);
    }
    private static void requestCleanup(SnapshotProbe probe) {
        if (!probe.managed || !probe.cleanupQueued.compareAndSet(false, true)) return;
        probe.cleanupState = "pending";
        cancelExpiration(probe);
        CLEANUP.execute(() -> restore(probe));
    }
    private static void restore(SnapshotProbe probe) {
        synchronized (LIFECYCLE) {
            if (current != probe) return;
            probe.cleanupState = "restoring";
            try {
                InstrumentationPreparation.setDynamicProbe(null, null);
                probe.cleanupState = "restored";
            } catch (java.io.IOException | RuntimeException failure) {
                probe.cleanupError = failure.getMessage() == null ? "Dynamic instrumentation cleanup failed" : failure.getMessage();
                probe.cleanupState = "failed";
            }
        }
    }
    static void validate(String owner, String method, int line, long limit, long seconds) {
        if (owner == null || !owner.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*") || owner.length() > 300)
            throw new IllegalArgumentException("Invalid class name");
        if (method == null || !method.matches("[A-Za-z_$][A-Za-z0-9_$]*") || method.length() > 200)
            throw new IllegalArgumentException("Invalid method name");
        if (line < -1 || line == 0 || limit < 1 || limit > 10000 || seconds < 1 || seconds > 3600)
            throw new IllegalArgumentException("Invalid line, hit limit or lifetime");
    }
    static void clear() { synchronized (LIFECYCLE) { cancelExpiration(current); current = null; } }
    /** Cheap non-consuming preflight for injected code before it builds variable arrays. */
    static boolean mayMatch(String owner, String method, int line) {
        SnapshotProbe probe = current;
        return probe == null || (probe.owner.equals(owner) && probe.method.equals(method)
            && (probe.line == -1 || probe.line == line) && System.nanoTime() - probe.deadlineNanos < 0
            && probe.hits.get() < probe.limit);
    }
    static boolean allow(String owner, String method, int line) {
        SnapshotProbe probe = current;
        if (probe == null) return true;
        if (!probe.owner.equals(owner) || !probe.method.equals(method) || (probe.line != -1 && probe.line != line) || System.nanoTime() - probe.deadlineNanos >= 0) return false;
        long previous;
        do { previous = probe.hits.get(); if (previous >= probe.limit) return false; }
        while (!probe.hits.compareAndSet(previous, previous + 1));
        if (previous + 1 == probe.limit) requestCleanup(probe);
        return true;
    }
    static String json() {
        SnapshotProbe probe = current;
        JsonObject value = new JsonObject(); value.addProperty("enabled", probe != null);
        if (probe != null) {
            value.addProperty("className", probe.owner); value.addProperty("methodName", probe.method); value.addProperty("line", probe.line);
            value.addProperty("maxHits", probe.limit); value.addProperty("hits", probe.hits.get());
            value.addProperty("remainingMillis", Math.max(0, TimeUnit.NANOSECONDS.toMillis(probe.deadlineNanos - System.nanoTime())));
            value.addProperty("active", probe.hits.get() < probe.limit && System.nanoTime() - probe.deadlineNanos < 0);
            if (probe.managed) {
                value.addProperty("dynamicCleanup", probe.cleanupState);
                if (!probe.cleanupError.isEmpty()) value.addProperty("dynamicCleanupError", probe.cleanupError);
            }
        }
        return value.toString();
    }
}
