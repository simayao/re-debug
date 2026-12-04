package com.github.redebug.agent;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One disk worker; admission bounds all active, waiting and writing recordings to 1024. */
final class BoundedRecordingWriter {
    private final ThreadPoolExecutor executor;
    BoundedRecordingWriter() { this(1024); }
    BoundedRecordingWriter(int capacity) {
        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(capacity), runnable -> {
            Thread thread = new Thread(runnable, "redebug-recording-writer");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    boolean submit(Runnable job) {
        try { executor.execute(job); return true; }
        catch (RejectedExecutionException rejected) { return false; }
    }

    int queueDepth() { return executor.getQueue().size(); }

    boolean shutdown(long millis) throws InterruptedException {
        executor.shutdown();
        return executor.awaitTermination(millis, TimeUnit.MILLISECONDS);
    }
}
