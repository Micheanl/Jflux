package vendor;

public final class Batch {
    public static int run(int count, int limit, boolean enabled) {
        int sum = 0;
        if (enabled && count > 0) {
            for (int i = 0; i < count; i++) {
                if ((i & 3) == 2) continue;
                try {
                    sum += Math.abs(limit) / (i - (limit & 255));
                } catch (ArithmeticException e) {
                    sum -= i;
                }
            }
        }
        return sum;
    }
}
