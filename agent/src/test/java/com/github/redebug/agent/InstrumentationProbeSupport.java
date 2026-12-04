package com.github.redebug.agent;

/** Kept outside the instrumented fixture package so request setup cannot trace itself. */
public final class InstrumentationProbeSupport {
    private InstrumentationProbeSupport() {}

    public static void prepare() throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        while (!InstrumentationPreparation.prepare()) {
            if (InstrumentationPreparation.phase().equals("failed")) throw new AssertionError(InstrumentationPreparation.error());
            if (!Recorder.status().equals("idle")) throw new AssertionError("preparation armed too early");
            if (System.nanoTime() > deadline) throw new AssertionError("preparation timed out");
            Thread.sleep(10);
        }
    }
    public static Recorder.RequestScope begin() {
        if (!Recorder.armNext()) throw new AssertionError("cannot arm recorder");
        return Recorder.begin(RequestCapture.wrap(new RecorderTest.FakeRequest(), 1024));
    }

    public static void finish(Recorder.RequestScope scope) {
        Recorder.finish(scope, new RecorderTest.FakeResponse(), null);
    }

    public static void assertPending(long expected) {
        if (Recorder.pendingAsync() != expected) throw new AssertionError("pending tasks: " + Recorder.pendingAsync());
    }

    public static void assertIdle() {
        awaitPublication();
        if (!"idle".equals(Recorder.status())) throw new AssertionError("state: " + Recorder.status());
    }

    public static void awaitPublication() {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while ("writing".equals(Recorder.status()) && System.nanoTime() < deadline) {
            try { Thread.sleep(5); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
        }
        if ("writing".equals(Recorder.status())) throw new AssertionError("publication timed out");
    }

    public static void assertWaiting() {
        if (!"waiting".equals(Recorder.status())) throw new AssertionError("state: " + Recorder.status());
    }
}
