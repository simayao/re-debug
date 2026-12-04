package com.github.redebug.agent;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Context propagation and one-shot settlement for instrumented asynchronous submissions. */
public final class AsyncContext {
    private static final ThreadLocal<SubmissionScope> SUBMITTING = new ThreadLocal<SubmissionScope>();
    private AsyncContext() {}

    public static void execute(Executor executor, Runnable task) {
        Objects.requireNonNull(executor, "executor");
        Runnable wrapped = wrap(task);
        try { executor.execute(wrapped); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
    }

    public static Future<?> submit(ExecutorService executor, Runnable task) {
        Objects.requireNonNull(executor, "executor");
        Runnable wrapped = wrap(task);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackFuture(executor.submit(wrapped), wrapped); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static <T> Future<T> submit(ExecutorService executor, Callable<T> task) {
        Objects.requireNonNull(executor, "executor");
        Callable<T> wrapped = wrap(task);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackFuture(executor.submit(wrapped), wrapped); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static <T> Future<T> submit(ExecutorService executor, Runnable task, T result) {
        Objects.requireNonNull(executor, "executor");
        Runnable wrapped = wrap(task);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackFuture(executor.submit(wrapped, result), wrapped); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static Runnable wrap(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (task instanceof TrackedTask) return task;
        Recorder.AsyncToken token = Recorder.captureAsync();
        return token == null ? task : new TrackedRunnable(task, token);
    }

    public static <T> Callable<T> wrap(Callable<T> task) {
        Objects.requireNonNull(task, "task");
        if (task instanceof TrackedTask) return task;
        Recorder.AsyncToken token = Recorder.captureAsync();
        return token == null ? task : new TrackedCallable<T>(task, token);
    }

    public static Object wrapTask(Object task) {
        // submit() already wrapped the business task. Its generated FutureTask must not add a second lease.
        if (task instanceof Future<?> && SUBMITTING.get() != null) return task;
        if (task instanceof Runnable) return wrap((Runnable) task);
        if (task instanceof Callable<?>) return wrap((Callable<?>) task);
        return task;
    }

    public static void rejected(Object task) { Recorder.rejectAsync(token(task)); }

    public static SubmissionScope enterSubmission(Object task) {
        if (!Recorder.isActive() && SUBMITTING.get() == null) return null;
        SubmissionScope scope = new SubmissionScope(task, SUBMITTING.get());
        SUBMITTING.set(scope);
        return scope;
    }

    public static void endSubmission(SubmissionScope scope) {
        if (scope == null) return;
        if (scope.previous == null) SUBMITTING.remove(); else SUBMITTING.set(scope.previous);
    }

    public static final class SubmissionScope {
        public final Object task;
        private final SubmissionScope previous;
        private SubmissionScope(Object task, SubmissionScope previous) { this.task = task; this.previous = previous; }
    }

    public static <T> Future<T> trackFuture(Future<T> future, Object task) {
        Recorder.AsyncToken token = token(task);
        if (token == null || future instanceof TrackedFuture<?>) return future;
        return new TrackedFuture<T>(future, token);
    }

    public static CompletableFuture<Void> runAsync(Runnable task) {
        Runnable wrapped = wrap(task);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackCompletion(CompletableFuture.runAsync(wrapped), token(wrapped)); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static CompletableFuture<Void> runAsync(Runnable task, Executor executor) {
        Objects.requireNonNull(executor, "executor");
        Runnable wrapped = wrap(task);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackCompletion(CompletableFuture.runAsync(wrapped, executor), token(wrapped)); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        Supplier<T> wrapped = wrap(supplier);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackCompletion(CompletableFuture.supplyAsync(wrapped), token(wrapped)); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    public static <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier, Executor executor) {
        Objects.requireNonNull(executor, "executor");
        Supplier<T> wrapped = wrap(supplier);
        SubmissionScope submission = enterSubmission(wrapped);
        try { return trackCompletion(CompletableFuture.supplyAsync(wrapped, executor), token(wrapped)); }
        catch (RuntimeException | Error failure) { rejected(wrapped); throw failure; }
        finally { endSubmission(submission); }
    }

    private static <T> CompletableFuture<T> trackCompletion(CompletableFuture<T> future, Recorder.AsyncToken token) {
        if (token != null) future.whenComplete((value, failure) -> {
            if (future.isCancelled()) Recorder.cancelAsync(token);
        });
        return future;
    }

    private static <T> Supplier<T> wrap(Supplier<T> supplier) {
        Objects.requireNonNull(supplier, "supplier");
        if (supplier instanceof TrackedTask) return supplier;
        Recorder.AsyncToken token = Recorder.captureAsync();
        return token == null ? supplier : new TrackedSupplier<T>(supplier, token);
    }

    private static Recorder.AsyncToken token(Object task) {
        return task instanceof TrackedTask ? ((TrackedTask) task).token() : null;
    }

    private interface TrackedTask { Recorder.AsyncToken token(); }

    private static final class TrackedRunnable implements Runnable, TrackedTask {
        private final Runnable task;
        private final Recorder.AsyncToken token;
        TrackedRunnable(Runnable task, Recorder.AsyncToken token) { this.task = task; this.token = token; }
        public Recorder.AsyncToken token() { return token; }
        public void run() {
            Recorder.AsyncScope scope = Recorder.resumeAsync(token);
            try { task.run(); } finally { Recorder.closeAsync(scope); }
        }
    }

    private static final class TrackedCallable<T> implements Callable<T>, TrackedTask {
        private final Callable<T> task;
        private final Recorder.AsyncToken token;
        TrackedCallable(Callable<T> task, Recorder.AsyncToken token) { this.task = task; this.token = token; }
        public Recorder.AsyncToken token() { return token; }
        public T call() throws Exception {
            Recorder.AsyncScope scope = Recorder.resumeAsync(token);
            try { return task.call(); } finally { Recorder.closeAsync(scope); }
        }
    }

    private static final class TrackedSupplier<T> implements Supplier<T>, TrackedTask {
        private final Supplier<T> supplier;
        private final Recorder.AsyncToken token;
        TrackedSupplier(Supplier<T> supplier, Recorder.AsyncToken token) { this.supplier = supplier; this.token = token; }
        public Recorder.AsyncToken token() { return token; }
        public T get() {
            Recorder.AsyncScope scope = Recorder.resumeAsync(token);
            try { return supplier.get(); } finally { Recorder.closeAsync(scope); }
        }
    }

    private static final class TrackedFuture<T> implements Future<T> {
        private final Future<T> delegate;
        private final Recorder.AsyncToken token;
        TrackedFuture(Future<T> delegate, Recorder.AsyncToken token) { this.delegate = delegate; this.token = token; }
        public boolean cancel(boolean mayInterrupt) {
            boolean cancelled = delegate.cancel(mayInterrupt);
            if (cancelled) Recorder.cancelAsync(token);
            return cancelled;
        }
        public boolean isCancelled() { return delegate.isCancelled(); }
        public boolean isDone() { return delegate.isDone(); }
        public T get() throws InterruptedException, ExecutionException { return delegate.get(); }
        public T get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            return delegate.get(timeout, unit);
        }
    }
}
