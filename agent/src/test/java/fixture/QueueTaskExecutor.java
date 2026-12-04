package fixture;

import java.util.*;
import java.util.concurrent.*;

/** Exercises Spring submit advice forwarding into an execute method on the same receiver. */
public final class QueueTaskExecutor extends AbstractExecutorService implements org.springframework.core.task.TaskExecutor {
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    private boolean shutdown;
    public void execute(Runnable task) { if (shutdown) throw new RejectedExecutionException(); tasks.add(task); }
    @Override public Future<?> submit(Runnable task) { return super.submit(task); }
    @Override public <T> Future<T> submit(Callable<T> task) { return super.submit(task); }
    @Override public <T> Future<T> submit(Runnable task, T result) { return super.submit(task, result); }
    public void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    public void shutdown() { shutdown = true; }
    public List<Runnable> shutdownNow() { shutdown = true; List<Runnable> result = new ArrayList<>(tasks); tasks.clear(); return result; }
    public boolean isShutdown() { return shutdown; }
    public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
    public boolean awaitTermination(long time, TimeUnit unit) { return isTerminated(); }
}
