package fixture;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

public final class FailureIsolationFixture {
    public static int handled() {
        try { return divide(0); }
        catch (@CatchMarker ArithmeticException expected) { return 9; }
    }
    public static int divide(int divisor) { return 1 / divisor; }
    public static int pendingOperands() {
        return combine(1,
            handled() > 0 ? 2 : 3);
    }
    private static int combine(int left, int right) { return left + right; }

    @Target(ElementType.TYPE_USE)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface CatchMarker {}
}
