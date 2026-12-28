package vendor;

public final class Choice {
    public static int price(int base, boolean flag, int a, int b, int factor) {
        return base + (Math.abs(flag ? a : b) + 3) * factor;
    }
}
