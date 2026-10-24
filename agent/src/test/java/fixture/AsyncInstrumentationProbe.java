package fixture;

import com.github.redebug.agent.InstrumentationProbeSupport;
import com.github.redebug.agent.Recorder;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class AsyncInstrumentationProbe {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("prepare")) {
            Class.forName("fixture.QueueTaskExecutor");
            InstrumentationProbeSupport.prepare();
        }
        try { run(); }
        catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
    }

    private static void run() throws Exception {
        Recorder.RequestScope request = InstrumentationProbeSupport.begin();
        AtomicInteger executed = new AtomicInteger();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch blocker = new CountDownLatch(1), started = new CountDownLatch(1);
        pool.execute(() -> { started.countDown(); await(blocker); });
        if (!started.await(2, TimeUnit.SECONDS)) throw new AssertionError("worker did not start");
        Future<?> cancelled = pool.submit((Runnable) executed::incrementAndGet);
        if (!cancelled.cancel(false)) throw new AssertionError("did not cancel");
        InstrumentationProbeSupport.assertPending(1); // The already running blocker still owns its lease.
        blocker.countDown();
        pool.shutdown();
        if (!pool.awaitTermination(2, TimeUnit.SECONDS)) throw new AssertionError("worker did not finish");
        InstrumentationProbeSupport.assertPending(0);
        try { pool.execute(() -> {}); throw new AssertionError("missing rejection"); }
        catch (RejectedExecutionException expected) { }

        QueueTaskExecutor spring = new QueueTaskExecutor();
        Future<Integer> queued = spring.submit((Callable<Integer>) () -> executed.incrementAndGet());
        InstrumentationProbeSupport.assertPending(1);
        if (!queued.cancel(false)) throw new AssertionError("Spring future did not cancel");
        InstrumentationProbeSupport.assertPending(0);
        CompletableFuture<Integer> completion = CompletableFuture.supplyAsync(executed::incrementAndGet, spring);
        InstrumentationProbeSupport.assertPending(1);
        if (!completion.cancel(false)) throw new AssertionError("completion did not cancel");
        InstrumentationProbeSupport.assertPending(0);

        Future<Integer> result = spring.submit(() -> executed.incrementAndGet(), 17);
        InstrumentationProbeSupport.assertPending(1);
        spring.drain();
        if (result.get() != 17 || executed.get() != 1) throw new AssertionError("changed task result");
        InstrumentationProbeSupport.assertPending(0);
        spring.shutdown();
        try { spring.submit((Runnable) () -> {}); throw new AssertionError("missing Spring rejection"); }
        catch (RejectedExecutionException expected) { }
        InstrumentationProbeSupport.assertPending(0);

        org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor realSpring =
            new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        realSpring.setCorePoolSize(1);
        realSpring.setMaxPoolSize(1);
        realSpring.setQueueCapacity(2);
        realSpring.initialize();
        CountDownLatch springBlocker = new CountDownLatch(1), springStarted = new CountDownLatch(1);
        try {
            Future<?> running = realSpring.submit((Runnable) () -> { springStarted.countDown(); await(springBlocker); });
            if (!springStarted.await(2, TimeUnit.SECONDS)) throw new AssertionError("Spring worker did not start");
            Future<?> queuedSpring = realSpring.submit((Runnable) executed::incrementAndGet);
            if (!queuedSpring.cancel(false)) throw new AssertionError("Spring queued task did not cancel");
            InstrumentationProbeSupport.assertPending(1);
            springBlocker.countDown();
            running.get(2, TimeUnit.SECONDS);
            InstrumentationProbeSupport.assertPending(0);
            org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor processor =
                new org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor();
            processor.setExecutor(realSpring);
            processor.setBeanFactory(new org.springframework.beans.factory.support.DefaultListableBeanFactory());
            AsyncAnnotatedService service = (AsyncAnnotatedService) processor.postProcessAfterInitialization(
                new AsyncAnnotatedService(), "asyncProbe");
            if (service.run(executed).get(2, TimeUnit.SECONDS) != 2) throw new AssertionError("@Async result changed");
            InstrumentationProbeSupport.assertPending(0);
        } finally { springBlocker.countDown(); realSpring.shutdown(); }
        try { realSpring.execute(() -> {}); throw new AssertionError("missing real Spring rejection"); }
        catch (RejectedExecutionException expected) { }
        InstrumentationProbeSupport.assertPending(0);

        Executor inline = Runnable::run;
        inline.execute(() -> executed.incrementAndGet());
        if (executed.get() != 3) throw new AssertionError("changed inline task");
        InstrumentationProbeSupport.finish(request);
        InstrumentationProbeSupport.assertIdle();
        System.out.println("PROBE_OK");
        System.exit(0);
    }

    private static void await(CountDownLatch latch) {
        try { if (!latch.await(2, TimeUnit.SECONDS)) throw new AssertionError("latch timed out"); }
        catch (InterruptedException failure) { throw new AssertionError(failure); }
    }
}
