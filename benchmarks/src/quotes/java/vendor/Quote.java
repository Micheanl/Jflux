package vendor;

public final class Quote {
    public static double total(long units, double price, double adjustment) {
        return units * price - 1.0;
    }

    public static String label(String text, int end) {
        return text.substring(0, end);
    }
}
