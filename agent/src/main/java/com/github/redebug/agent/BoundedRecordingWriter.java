package com.github.redebug.agent;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One disk worker and one waiting recording; overload never runs I/O on the submitting thread. */
final class BoundedRecordingWriter {
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(1), runnable -> {
            Thread thread = new Thread(runnable, "redebug-recording-writer");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());

    boolean submit(Runnable job) {
        try { executor.execute(job); return true; }
        catch (RejectedExecutionException rejected) { return false; }
    }

    boolean shutdown(long millis) throws InterruptedException {
        executor.shutdown();
        return executor.awaitTermination(millis, TimeUnit.MILLISECONDS);
    }
}
