package com.github.redebug.agent;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Context propagation adapters used by instrumented application call sites. */
public final class AsyncContext {
    private AsyncContext() {}

    public static void execute(Executor executor, Runnable task) {
        executor.execute(wrap(task));
    }

    public static Future<?> submit(ExecutorService executor, Runnable task) {
        return executor.submit(wrap(task));
    }

    public static <T> Future<T> submit(ExecutorService executor, Callable<T> task) {
        return executor.submit(wrap(task));
    }

    public static Runnable wrap(final Runnable task) {
        final Recorder.AsyncToken token = Recorder.captureAsync();
        return new Runnable() {
            @Override public void run() {
                Recorder.AsyncScope scope = Recorder.resumeAsync(token);
                try { task.run(); } finally { Recorder.closeAsync(scope); }
            }
        };
    }

    public static <T> Callable<T> wrap(final Callable<T> task) {
        final Recorder.AsyncToken token = Recorder.captureAsync();
        return new Callable<T>() {
            @Override public T call() throws Exception {
                Recorder.AsyncScope scope = Recorder.resumeAsync(token);
                try { return task.call(); } finally { Recorder.closeAsync(scope); }
            }
        };
    }
}
