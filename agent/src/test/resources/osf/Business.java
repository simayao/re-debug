package fixture.osf;

public class Business {
    public static boolean fail;
    public static void work() {
        int value = 42;
        if (fail) throw new IllegalStateException("osf-business-failure");
        if (value != 42) throw new AssertionError();
    }
}
