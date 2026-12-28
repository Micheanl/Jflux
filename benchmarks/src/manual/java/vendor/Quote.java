package vendor;

public final class Quote {
    public static double total(long units, double price, double adjustment) {
        return units * price + adjustment - 1.0;
    }

    public static String label(String text, int end) {
        return text.trim().substring(0, end);
    }
}
