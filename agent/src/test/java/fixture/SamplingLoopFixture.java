package fixture;

public class SamplingLoopFixture {
    public static int calculate(int count) {
        int total = 0;
        for (int i = 0; i < count; i++) {
            total += i;
        }
        return total;
    }
}
