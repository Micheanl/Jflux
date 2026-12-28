package vendor;

public final class Types {
    public int calls;

    public static boolean adjust(boolean value) { return value; }
    public static byte adjust(byte value) { return value; }
    public static short adjust(short value) { return value; }
    public static char adjust(char value) { return value; }
    public static int adjust(int value) { return value; }
    public static float adjust(float value) { return value; }

    public static long adjust(long left, long right, long factor) {
        long sum = left + right;
        return sum;
    }

    public double subtotal(long count, double price) {
        calls++;
        if (count < 0) throw new IllegalArgumentException("negative count");
        return count * price;
    }

    public double total(long count, double price, double rate, int fee) {
        return subtotal(count, price) + fee;
    }

    public static String label(String text, String suffix) {
        String name = text.trim();
        return name;
    }

    public static Object[] copy(Object[] values) {
        return values;
    }

    public Types add(int delta) {
        calls += delta;
        return this;
    }

    public static Types update(int delta, Types value) {
        return value;
    }

    public static boolean accepts(int score, int minimum) {
        if (score >= minimum) return true;
        return false;
    }
}
