package com.github.redebug.agent;

import java.lang.instrument.Instrumentation;
import java.util.*;

/** One process, one preparation attempt. New loads and retransforms share the same transformer. */
final class InstrumentationPreparation {
    private static volatile InstrumentationPreparation current;
    private final Instrumentation instrumentation;
    private final AgentConfig config;
    private final LineTraceTransformer transformer;
    private volatile String phase;
    private volatile String error = "";
    private volatile long nanos;
    private volatile int completed, skipped;
    private InstrumentationPreparation(Instrumentation instrumentation, AgentConfig config, LineTraceTransformer transformer) {
        this.instrumentation = instrumentation; this.config = config; this.transformer = transformer;
        phase = config.lazyInstrumentation ? "unprepared" : "ready";
    }
    static void initialize(Instrumentation instrumentation, AgentConfig config, LineTraceTransformer transformer) {
        current = new InstrumentationPreparation(instrumentation, config, transformer);
    }
    static synchronized boolean prepare() {
        InstrumentationPreparation value = current;
        if (value == null || value.phase.equals("ready")) return true;
        if (!value.phase.equals("unprepared")) return false;
        value.phase = "preparing";
        Thread worker = new Thread(value::run, "redebug-instrumentation-prepare"); worker.setDaemon(true); worker.start();
        return false;
    }
    private void run() {
        long start = System.nanoTime(), failuresBefore = PerformanceDiagnostics.failures.sum();
        try {
            // Enable first so concurrently loaded application classes cannot fall into a gap.
            transformer.enable();
            ReDebugAgent.installFramework(instrumentation, true);
            List<Class<?>> batch = new ArrayList<>();
            for (Class<?> type : instrumentation.getAllLoadedClasses()) {
                if (!config.includes(type.getName()) || type.isInterface() || type.isAnnotation() || type.isArray()) continue;
                if (!config.projectClasses.accepts(type)) continue;
                if (!instrumentation.isModifiableClass(type)) { skipped++; continue; }
                batch.add(type);
                if (batch.size() == 32) { retransform(batch); batch.clear(); }
            }
            retransform(batch);
            if (PerformanceDiagnostics.failures.sum() != failuresBefore || skipped > 0)
                throw new IllegalStateException("Incomplete instrumentation: failures=" + (PerformanceDiagnostics.failures.sum() - failuresBefore) + ", unmodifiable=" + skipped);
            phase = "ready";
        } catch (Throwable failure) {
            error = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
            phase = "failed";
            PerformanceDiagnostics.failure("instrumentation preparation", failure);
        } finally { nanos = System.nanoTime() - start; }
    }
    private void retransform(List<Class<?>> batch) throws Exception {
        if (batch.isEmpty()) return;
        instrumentation.retransformClasses(batch.toArray(new Class<?>[0])); completed += batch.size();
    }
    /** Update the optional method inclusion for one explicitly requested class. */
    static synchronized void setDynamicProbe(String owner, String method) throws java.io.IOException {
        InstrumentationPreparation value = current;
        if (value == null) throw new java.io.IOException("Instrumentation is unavailable");
        if (owner != null && (!value.config.includes(owner) || value.config.excludesMethod(owner, method)))
            throw new java.io.IOException("Class outside configured packages or method explicitly excluded");
        if (owner != null && !value.config.captureLines) throw new java.io.IOException("Agent was started without line snapshots");
        if (value.phase.equals("preparing") || value.phase.equals("failed")) throw new java.io.IOException("Instrumentation preparation is not ready");
        LineTraceTransformer.DynamicTarget previous = value.transformer.dynamicTarget();
        LineTraceTransformer.DynamicTarget next = owner != null && !value.config.includesMethod(owner, method)
            ? new LineTraceTransformer.DynamicTarget(owner, method) : null;
        if ((previous == null && next == null) || (previous != null && next != null && previous.matches(next.owner, next.method))) return;
        if (value.phase.equals("unprepared")) { value.transformer.setDynamicTarget(next); return; }
        List<Class<?>> targets = new ArrayList<Class<?>>();
        for (Class<?> type : value.instrumentation.getAllLoadedClasses()) {
            String name = type.getName();
            if ((previous == null || !previous.owner.equals(name)) && (next == null || !next.owner.equals(name))) continue;
            if (!value.config.projectClasses.accepts(type)) continue;
            if (!value.instrumentation.isModifiableClass(type)) throw new java.io.IOException("Target class cannot be retransformed: " + name);
            targets.add(type);
            if (targets.size() > 64) throw new java.io.IOException("Too many class-loader instances for the target");
        }
        if (!targets.isEmpty() && !value.instrumentation.isRetransformClassesSupported()) throw new java.io.IOException("JVM does not support class retransformation");
        Class<?>[] classes = targets.toArray(new Class<?>[targets.size()]);
        long failures = PerformanceDiagnostics.failures.sum();
        value.transformer.setDynamicTarget(next);
        try {
            if (classes.length > 0) value.instrumentation.retransformClasses(classes);
            if (PerformanceDiagnostics.failures.sum() != failures) throw new java.io.IOException("Instrumentation reported a transformation failure");
        } catch (Throwable failure) {
            value.transformer.setDynamicTarget(previous);
            long rollbackFailures = PerformanceDiagnostics.failures.sum();
            try {
                if (classes.length > 0) value.instrumentation.retransformClasses(classes);
                if (PerformanceDiagnostics.failures.sum() != rollbackFailures) throw new java.io.IOException("Rollback transformation reported a failure");
            } catch (Throwable rollback) { PerformanceDiagnostics.failure("dynamic probe rollback", rollback); throw new java.io.IOException("Dynamic instrumentation failed and rollback failed", rollback); }
            throw new java.io.IOException("Dynamic instrumentation failed", failure);
        }
    }

    static String state(String recorderState) {
        InstrumentationPreparation value = current;
        return value != null && (value.phase.equals("preparing") || value.phase.equals("failed")) ? value.phase : recorderState;
    }
    static String error() { return current == null ? "" : current.error; }
    static String phase() { return current == null ? "ready" : current.phase; }
    static String json() {
        InstrumentationPreparation value = current;
        return "{\"phase\":\"" + phase() + "\",\"mode\":\"" + (value != null && value.config.lazyInstrumentation ? "lazy" : "eager")
            + "\",\"elapsedNanos\":" + (value == null ? 0 : value.nanos) + ",\"classesPrepared\":" + (value == null ? 0 : value.completed)
            + ",\"classesSkipped\":" + (value == null ? 0 : value.skipped) + "}";
    }
}
