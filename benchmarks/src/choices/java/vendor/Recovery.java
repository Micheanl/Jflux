package vendor;

public final class Recovery {
    public static long total(long base, boolean flag, int a, int b, int divisor) {
        return base + (flag ? a : b) / divisor;
    }
}
