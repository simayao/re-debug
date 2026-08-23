package com.github.redebug.agent;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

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

    public static CompletableFuture<Void> runAsync(Runnable task) {
        return CompletableFuture.runAsync(wrap(task));
    }

    public static CompletableFuture<Void> runAsync(Runnable task, Executor executor) {
        return CompletableFuture.runAsync(wrap(task), executor);
    }

    public static <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        return CompletableFuture.supplyAsync(wrap(supplier));
    }

    public static <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier, Executor executor) {
        return CompletableFuture.supplyAsync(wrap(supplier), executor);
    }

    private static <T> Supplier<T> wrap(final Supplier<T> supplier) {
        final Recorder.AsyncToken token = Recorder.captureAsync();
        return new Supplier<T>() {
            @Override public T get() {
                Recorder.AsyncScope scope = Recorder.resumeAsync(token);
                try { return supplier.get(); } finally { Recorder.closeAsync(scope); }
            }
        };
    }
}
