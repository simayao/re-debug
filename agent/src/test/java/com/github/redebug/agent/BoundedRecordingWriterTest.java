package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

final class BoundedRecordingWriterTest {
    @Test void fullQueueRejectsWithoutRunningOnCallerAndShutdownDrainsAcceptedJobs() throws Exception {
        BoundedRecordingWriter writer = new BoundedRecordingWriter(1);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        try {
            assertTrue(writer.submit(() -> {
                entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertTrue(writer.submit(calls::incrementAndGet));
            assertFalse(writer.submit(calls::incrementAndGet));
            assertEquals(0, calls.get());
        } finally { release.countDown(); assertTrue(writer.shutdown(2000)); }
        assertEquals(1, calls.get());
        assertFalse(writer.submit(calls::incrementAndGet));
    }
}
