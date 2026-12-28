package vendor;

public final class Handlers {
    public static int parse(int base, String text, int[] audit) {
        return base + Integer.parseInt(text) * 2;
    }

    public static long divide(long left, long right, int[] audit) {
        long quotient = left / right;
        return quotient;
    }

    public static String text(String value, String fallback) {
        try {
            return value.trim();
        } catch (NullPointerException error) {
            return "outer";
        }
    }
}
