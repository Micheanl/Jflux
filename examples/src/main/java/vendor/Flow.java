package vendor;

public final class Flow {
    public int checks;
    public int finished;
    public int charged;

    public static int sum(int rounds, int cap) {
        int total = 0;
        for (int i = 0; i < rounds; i++) total += i + 1;
        return total;
    }

    public int charge(int quantity, int fee) {
        try {
            return 120 / quantity;
        } finally {
            charged += Math.abs(fee);
        }
    }

    public boolean eligible(int rounds) {
        checks++;
        return rounds > 0;
    }

    public int score(int rounds, int price, int fee, boolean open, boolean bypass) {
        if ((open && eligible(rounds)) || bypass) {
            int total = 0;
            outer:
            for (int i = 0; i < rounds; i++) {
                for (int j = 0; j < 4; j++) {
                    if (i == 5) break outer;
                    if (j == 1) continue;
                    total += Math.abs(price);
                }
            }
            return total + Math.max(fee, 0);
        }
        return 0;
    }

    public int guarded(int value, int divisor) {
        try {
            if (value == Integer.MIN_VALUE) throw new ArithmeticException("overflow");
            return Math.abs(value);
        } catch (ArithmeticException error) {
            return Math.min(value, 0);
        } finally {
            finished++;
        }
    }

    public int unchecked(int value, int divisor) {
        try {
            if (value == Integer.MIN_VALUE) throw new IllegalArgumentException("overflow");
            return Math.abs(value);
        } finally {
            finished++;
        }
    }
}
