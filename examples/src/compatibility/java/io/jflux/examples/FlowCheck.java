package io.jflux.examples;

import java.util.SplittableRandom;
import vendor.Flow;

public final class FlowCheck {
    private final Flow flow = new Flow();
    private final boolean patched;
    private int cases;

    private FlowCheck(boolean patched) {
        this.patched = patched;
    }

    private void verify(int rounds, int price, int fee, boolean open, boolean bypass) {
        cases++;
        int before = flow.checks;
        int actual = flow.score(rounds, price, fee, open, bypass);
        boolean evaluated = patched ? !bypass && !open : open;
        boolean enters = patched ? !bypass && (open || rounds > 0) : bypass || (open && rounds > 0);
        int visits = 3 * Math.min(5, Math.max(0, rounds));
        long unit = Math.abs((long) price) + (patched ? 2 : 0);
        long charge = fee > 0 ? (patched ? 2L : 1L) * fee : 0;
        int expected = enters ? (int) (visits * unit + charge) : 0;
        if (actual != expected || flow.checks - before != (evaluated ? 1 : 0)) {
            throw new AssertionError("Guard or loop mismatch at case " + cases);
        }
        checkErrors(price, fee);
        checkLimit(Math.min(rounds, 64), fee);
        checkCharge(price, fee);
    }

    private void checkLimit(int rounds, int cap) {
        int n = Math.max(0, patched ? Math.min(rounds, cap) : rounds);
        if (Flow.sum(rounds, cap) != n * (n + 1) / 2) {
            throw new AssertionError("Loop bound mismatch at case " + cases);
        }
    }

    private void checkCharge(int quantity, int fee) {
        int before = flow.charged;
        try {
            int amount = flow.charge(quantity, fee);
            if (quantity == 0 || amount != 120 / quantity) {
                throw new AssertionError("Return mismatch at case " + cases);
            }
        } catch (ArithmeticException error) {
            if (quantity != 0) throw error;
        }
        int expected = (int) Math.abs((long) fee) + (patched ? 1 : 0);
        if (flow.charged - before != expected) {
            throw new AssertionError("Cleanup charge mismatch at case " + cases);
        }
    }

    private void checkErrors(int value, int divisor) {
        boolean overflow = value == Integer.MIN_VALUE;
        boolean divideByZero = patched && divisor == 0;
        int quotient = divideByZero ? 0 : (int) (Math.abs((long) value) / (patched ? divisor : 1));
        int fallback = (value < 0 ? value : 0) + (patched ? 1 : 0);
        int before = flow.finished;
        int expected = overflow || divideByZero ? fallback : quotient;
        if (flow.guarded(value, divisor) != expected || flow.finished != before + 1) {
            throw new AssertionError("Catch or finally mismatch at case " + cases);
        }
        try {
            int result = flow.unchecked(value, divisor);
            if (overflow || divideByZero || result != quotient) {
                throw new AssertionError("Expected propagation or different quotient at case " + cases);
            }
        } catch (IllegalArgumentException error) {
            if (!overflow || !"overflow".equals(error.getMessage())) throw error;
        } catch (ArithmeticException error) {
            if (overflow || !divideByZero) throw error;
        }
        if (flow.finished != before + 2) throw new AssertionError("Finally mismatch at case " + cases);
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        FlowCheck test = new FlowCheck("patched".equals(args[0]));
        int[] edges = {Integer.MIN_VALUE, -8, -1, 0, 1, 4, Integer.MAX_VALUE};
        for (int n : new int[]{Integer.MIN_VALUE, -1, 0, 1, 4, 5, 6, Integer.MAX_VALUE}) {
            for (int price : edges) {
                for (int fee : edges) {
                    for (int bits = 0; bits < 4; bits++) {
                        test.verify(n, price, fee, (bits & 1) != 0, (bits & 2) != 0);
                    }
                }
            }
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 10000; i++) {
            test.verify(random.nextInt(-2, 12), random.nextInt(), random.nextInt(-8, 9),
                    random.nextBoolean(), random.nextBoolean());
        }
        System.out.println("PASS " + args[0] + " " + test.cases + " control-flow cases");
    }
}
