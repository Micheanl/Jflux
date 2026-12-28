package vendor;

public final class Joins {
    public static int abs(boolean left, int a, int b) {
        return Math.abs(left ? a : b);
    }

    public static long scale(boolean left, long a, long b) {
        return (left ? a : b) + 3L;
    }

    public static String pick(boolean first, boolean second, String a, String b, String c) {
        String chosen = first ? a : second ? b : c;
        return chosen;
    }

    public static int next(boolean left, int[] counts) {
        return left ? take(counts, 0) : take(counts, 1);
    }

    public static int take(int[] counts, int side) {
        return ++counts[side];
    }

    public static StringBuilder buffer(boolean left, String a, String b) {
        return new StringBuilder(Integer.parseInt(left ? a : b));
    }

    public static long parse(boolean left, String a, String b, long base, double rate, int[] audit) {
        return combine(prefix(audit), base, rate, Integer.parseInt(left ? a : b));
    }

    private static int[] prefix(int[] audit) {
        audit[0]++;
        return audit;
    }

    private static long combine(int[] audit, long base, double rate, int value) {
        audit[2]++;
        return base + (long) (rate * value);
    }
}
