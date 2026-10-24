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
