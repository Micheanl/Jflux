package vendor;

public final class Recovery {
    public static long total(long base, boolean flag, int a, int b, int divisor) {
        int value;
        try {
            value = (flag ? a : b) / divisor;
        } catch (ArithmeticException error) {
            value = -1;
        }
        return base + value;
    }
}
