package io.jflux.examples;

import java.math.BigInteger;
import java.util.SplittableRandom;
import vendor.Handlers;

public final class HandlerCheck {
    private final boolean patched;
    private final int[] audit = {17};
    private int cases;

    private HandlerCheck(boolean patched) {
        this.patched = patched;
    }

    private void cleanup(int before) {
        if (audit[0] != before + (patched ? 1 : 0)) throw new AssertionError("Cleanup count at " + cases);
        cases++;
    }

    private void parse(int base, String input, Integer value) {
        int before = audit[0];
        try {
            int result = Handlers.parse(base, input, audit);
            if (value == null && !patched) throw new AssertionError("Expected parse failure");
            long adjusted = value == null ? -7 : value.longValue() + (patched ? 1 : 0);
            if (result != (int) (base + 2 * adjusted)) throw new AssertionError("Lost outer arithmetic");
        } catch (NumberFormatException failure) {
            if (patched || value != null) throw failure;
        }
        cleanup(before);
    }

    private void divide(long left, long right) {
        int before = audit[0];
        if (right == 0) {
            try {
                Handlers.divide(left, right, audit);
                throw new AssertionError("Expected division by zero");
            } catch (ArithmeticException expected) {
                cleanup(before);
                return;
            }
        }
        long quotient = BigInteger.valueOf(left).divide(BigInteger.valueOf(right)).longValue();
        if (Handlers.divide(left, right, audit) != quotient + (patched ? 1L : 0L)) {
            throw new AssertionError("Wrong wide result");
        }
        cleanup(before);
    }

    private void checkExceptions() {
        String fallback = new String("backup");
        String expected = patched ? fallback : "outer";
        if (Handlers.text(null, fallback) != expected || !"outer".equals(Handlers.text(null, null))
                || !"normal".equals(Handlers.text(" normal ", null))) {
            throw new AssertionError("Incorrect handler priority or reference identity");
        }
        try {
            Handlers.divide(1, 0, null);
            throw new AssertionError("Missing exceptional exit");
        } catch (ArithmeticException original) {
            if (patched) throw original;
        } catch (NullPointerException cleanup) {
            if (!patched) throw cleanup;
        }
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        HandlerCheck test = new HandlerCheck("patched".equals(args[0]));
        test.checkExceptions();
        for (int base : new int[]{Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
            for (String invalid : new String[]{null, "", "bad", "2147483648", "-2147483649"}) {
                test.parse(base, invalid, null);
            }
            test.parse(base, Integer.toString(base), base);
        }
        long[] edges = {Long.MIN_VALUE, -1, 0, 1, Long.MAX_VALUE};
        for (long x : edges) {
            for (long y : edges) test.divide(x, y);
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 1024; i++) {
            int value = random.nextInt();
            test.parse(random.nextInt(), Integer.toString(value), value);
            test.divide(random.nextLong(), random.nextInt(-128, 129));
        }
        System.out.println("PASS " + args[0] + " " + test.cases + " handler cases plus nested and abrupt exits");
    }
}
