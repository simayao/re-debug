package com.github.redebug.agent;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;

/** Best-effort process metrics; an unavailable measurement is represented as null. */
final class JvmMetrics {
    private JvmMetrics() {}

    static String json() {
        try {
            MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            long gcCount = 0, gcMillis = 0; boolean hasCount = false, hasTime = false;
            for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                long count = gc.getCollectionCount(), time = gc.getCollectionTime();
                if (count >= 0) { gcCount += count; hasCount = true; }
                if (time >= 0) { gcMillis += time; hasTime = true; }
            }
            long cpuNanos = -1;
            java.lang.management.OperatingSystemMXBean operating = ManagementFactory.getOperatingSystemMXBean();
            if (operating instanceof com.sun.management.OperatingSystemMXBean)
                cpuNanos = ((com.sun.management.OperatingSystemMXBean) operating).getProcessCpuTime();
            return "{\"heapUsedBytes\":" + number(heap.getUsed()) + ",\"heapCommittedBytes\":" + number(heap.getCommitted())
                + ",\"heapMaxBytes\":" + number(heap.getMax()) + ",\"threadCount\":" + ManagementFactory.getThreadMXBean().getThreadCount()
                + ",\"gcCount\":" + number(hasCount ? gcCount : -1) + ",\"gcTimeMillis\":" + number(hasTime ? gcMillis : -1)
                + ",\"processCpuTimeNanos\":" + number(cpuNanos) + ",\"uptimeMillis\":" + number(ManagementFactory.getRuntimeMXBean().getUptime()) + "}";
        } catch (RuntimeException | LinkageError unavailable) { return "null"; }
    }
    private static String number(long value) { return value < 0 ? "null" : Long.toString(value); }
}
