package fixture;

import com.github.redebug.agent.InstrumentationProbeSupport;
import com.github.redebug.agent.Recorder;

public final class InstrumentationProbe {
    public static void main(String[] args) {
        Recorder.RequestScope request = InstrumentationProbeSupport.begin();
        if (handle() != 7 || after() != 9 || locallyCaught() != 5) throw new AssertionError("changed result");
        try { new BrokenConstructor(); throw new AssertionError("missing failure"); }
        catch (IllegalStateException expected) { }
        if (wideReturn() != 123L || doubleReturn() != 2.5 || referenceReturn() == null) {
            throw new AssertionError("changed return value");
        }
        voidReturn();
        if (currentTimeMillis() != 42) throw new AssertionError("rewrote application clock");
        new SameNamedExecutor().execute(() -> {});
        System.currentTimeMillis();
        InstrumentationProbeSupport.finish(request);
        System.out.println("PROBE_OK");
        System.exit(0);
    }

    static int handle() {
        try { return divide(0); }
        catch (ArithmeticException expected) { return 7; }
    }
    static int divide(int divisor) { return 1 / divisor; }
    static int after() { return 9; }
    static int locallyCaught() {
        try { throw new IllegalArgumentException("caught here"); }
        catch (IllegalArgumentException expected) { return 5; }
    }
    static long wideReturn() { return 123L; }
    static double doubleReturn() { return 2.5; }
    static Object referenceReturn() { return new Object(); }
    static void voidReturn() { }
    static int currentTimeMillis() { return 42; }

    public static final class BrokenConstructor {
        public BrokenConstructor() { throw new IllegalStateException("constructor failure"); }
    }
    public static final class SameNamedExecutor {
        public int execute(Runnable task) { return 1; }
    }
}
