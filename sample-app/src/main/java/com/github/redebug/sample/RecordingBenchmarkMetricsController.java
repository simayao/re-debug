package com.github.redebug.sample;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

/** Enabled only in the isolated sample JVM used by benchmark-recording.py. */
@RestController
@ConditionalOnProperty(name = "redebug.benchmark.enabled", havingValue = "true")
public class RecordingBenchmarkMetricsController {
    @GetMapping("/benchmark/loop")
    public Map<String, Object> loop(@RequestParam(defaultValue = "100") int iterations) {
        if (iterations < 1 || iterations > 10000) throw new IllegalArgumentException("iterations must be 1..10000");
        long total = 0;
        for (int i = 0; i < iterations; i++) {
            total += (i * 3L) % 97;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("iterations", iterations);
        result.put("total", total);
        return result;
    }

    @GetMapping("/benchmark/metrics")
    public Map<String, Object> metrics() {
        Map<String, Object> result = new LinkedHashMap<>();
        java.lang.management.OperatingSystemMXBean operating = ManagementFactory.getOperatingSystemMXBean();
        result.put("processCpuNanos", operating instanceof com.sun.management.OperatingSystemMXBean
            ? ((com.sun.management.OperatingSystemMXBean) operating).getProcessCpuTime() : null);
        result.put("heapUsedBytes", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        long collections = 0, gcMillis = 0;
        boolean countAvailable = false, timeAvailable = false;
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (collector.getCollectionCount() >= 0) { collections += collector.getCollectionCount(); countAvailable = true; }
            if (collector.getCollectionTime() >= 0) { gcMillis += collector.getCollectionTime(); timeAvailable = true; }
        }
        result.put("gcCollections", countAvailable ? collections : null);
        result.put("gcMillis", timeAvailable ? gcMillis : null);
        java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        Map<String, Long> allocations = new LinkedHashMap<>();
        if (threads instanceof com.sun.management.ThreadMXBean) {
            com.sun.management.ThreadMXBean extended = (com.sun.management.ThreadMXBean) threads;
            if (extended.isThreadAllocatedMemorySupported()) {
                if (!extended.isThreadAllocatedMemoryEnabled()) extended.setThreadAllocatedMemoryEnabled(true);
                for (long id : threads.getAllThreadIds()) {
                    long bytes = extended.getThreadAllocatedBytes(id);
                    if (bytes >= 0) allocations.put(Long.toString(id), bytes);
                }
            }
        }
        result.put("threadAllocatedBytes", allocations);
        return result;
    }
}
