package com.github.redebug.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotProbeTest {
    @AfterEach void clear() { SnapshotProbe.clear(); }
    @Test void exactMethodLineAndClearAreEnforced() {
        SnapshotProbe.install("demo.Service", "run", 42, 2, 60);
        assertFalse(SnapshotProbe.mayMatch("demo.Other", "run", 42));
        assertFalse(SnapshotProbe.mayMatch("demo.Service", "run", 41));
        assertTrue(SnapshotProbe.mayMatch("demo.Service", "run", 42));
        assertTrue(SnapshotProbe.mayMatch("demo.Service", "run", 42));
        assertTrue(SnapshotProbe.json().contains("\"hits\":0"));
        assertFalse(SnapshotProbe.allow("demo.Other", "run", 42));
        assertFalse(SnapshotProbe.allow("demo.Service", "other", 42));
        assertFalse(SnapshotProbe.allow("demo.Service", "run", 41));
        assertTrue(SnapshotProbe.allow("demo.Service", "run", 42));
        assertTrue(SnapshotProbe.allow("demo.Service", "run", 42));
        assertFalse(SnapshotProbe.allow("demo.Service", "run", 42));
        assertFalse(SnapshotProbe.mayMatch("demo.Service", "run", 42));
        SnapshotProbe.clear(); assertTrue(SnapshotProbe.allow("anything", "anything", 3));
        assertThrows(IllegalArgumentException.class, () -> SnapshotProbe.install("bad/name", "run", -1, 1, 1));
    }
    @Test void concurrentHitsCannotExceedLimit() throws Exception {
        SnapshotProbe.install("demo.Service", "run", -1, 50, 60);
        ExecutorService pool = Executors.newFixedThreadPool(8); AtomicInteger hits = new AtomicInteger();
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 500; i++) futures.add(pool.submit(() -> { if (SnapshotProbe.allow("demo.Service", "run", 5)) hits.incrementAndGet(); }));
            for (Future<?> future : futures) future.get();
            assertEquals(50, hits.get());
        } finally { pool.shutdownNow(); }
    }
    @Test void expiredProbeStopsSnapshotsUntilExplicitlyCleared() throws Exception {
        SnapshotProbe.install("demo.Service", "run", -1, 5, 1);
        Thread.sleep(1100);
        assertFalse(SnapshotProbe.allow("demo.Service", "run", 10));
        assertTrue(SnapshotProbe.json().contains("\"active\":false"));
        SnapshotProbe.clear(); assertTrue(SnapshotProbe.allow("demo.Service", "run", 10));
    }
}
