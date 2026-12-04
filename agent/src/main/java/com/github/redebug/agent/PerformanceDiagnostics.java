package com.github.redebug.agent;

import java.util.*;
import java.util.concurrent.atomic.LongAdder;

/** Process-wide counters. Timings are cumulative transformer time, never startup wall time. */
final class PerformanceDiagnostics {
    static final LongAdder visited = new LongAdder(), business = new LongAdder(), framework = new LongAdder();
    static final LongAdder inputBytes = new LongAdder(), outputBytes = new LongAdder(), asmNanos = new LongAdder(), frameworkNanos = new LongAdder();
    static final LongAdder failures = new LongAdder(), retries = new LongAdder(), reducedMethods = new LongAdder();
    static volatile long premainNanos;
    private static volatile boolean detailed;
    private static final Set<String> reported = new HashSet<>();
    private static final Map<String, Long> slowest = new HashMap<>();
    private PerformanceDiagnostics() {}
    static void configure(boolean enabled) { detailed = enabled; }
    static void transformed(String name, int before, int after, long nanos) {
        business.increment(); inputBytes.add(before); outputBytes.add(after); asmNanos.add(nanos);
        if (detailed) synchronized (slowest) {
            slowest.put(name, nanos);
            if (slowest.size() > 20) {
                String minimum = Collections.min(slowest.entrySet(), Map.Entry.comparingByValue()).getKey(); slowest.remove(minimum);
            }
        }
    }
    static void failure(String name, Throwable cause) {
        failures.increment();
        String signature = cause.getClass().getName() + ":" + String.valueOf(cause.getMessage()).replaceAll("[0-9]+", "#");
        synchronized (reported) {
            if (reported.contains(signature) || reported.size() >= 5) return;
            reported.add(signature);
            System.err.println("[ReDebug] Cannot instrument " + name + ": " + cause + "; see /status instrumentation counters for totals");
            cause.printStackTrace(System.err);
        }
    }
    static String error() { return failures.sum() == 0 ? "" : "Instrumentation failures: " + failures.sum() + "; some capture capabilities are degraded"; }
    static String json() {
        return "{\"visitedClasses\":" + visited.sum() + ",\"businessClasses\":" + business.sum()
            + ",\"frameworkClasses\":" + framework.sum() + ",\"inputBytes\":" + inputBytes.sum()
            + ",\"outputBytes\":" + outputBytes.sum() + ",\"asmCumulativeNanos\":" + asmNanos.sum()
            + ",\"frameworkCumulativeNanos\":" + frameworkNanos.sum() + ",\"premainNanos\":" + premainNanos
            + ",\"failures\":" + failures.sum() + ",\"retries\":" + retries.sum()
            + ",\"reducedMethods\":" + reducedMethods.sum() + "}";
    }
    static void report() {
        if (!detailed) return;
        System.err.println("[ReDebug] Instrumentation metrics " + json());
        synchronized (slowest) {
            List<Map.Entry<String, Long>> rows = new ArrayList<>(slowest.entrySet());
            rows.sort(Collections.reverseOrder(Map.Entry.comparingByValue()));
            for (Map.Entry<String, Long> entry : rows) System.err.println("[ReDebug] Slow class " + entry.getKey() + " " + entry.getValue() / 1000000.0 + "ms");
        }
    }
}
