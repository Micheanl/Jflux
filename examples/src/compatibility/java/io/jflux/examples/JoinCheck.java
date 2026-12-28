package io.jflux.examples;

import java.util.SplittableRandom;
import vendor.Joins;

public final class JoinCheck {
    private final boolean patched;
    private final int[] counts = {-4, 7};
    private int cases;

    private JoinCheck(boolean patched) {
        this.patched = patched;
    }

    private void check(boolean left, long a, long b) {
        long selected = left ? a : b;
        long expected = patched ? (selected << 1) + 3 : selected + 3;
        int magnitude = (int) Math.abs((long) (int) selected);
        if (Joins.scale(left, a, b) != expected
                || Joins.abs(left, (int) a, (int) b) != magnitude + (patched ? 1 : 0)) {
            throw new AssertionError("Incorrect merged value at case " + cases);
        }
        int side = left ? 0 : 1;
        int prior = counts[side];
        int other = counts[1 - side];
        int result = Joins.next(left, counts);
        if (counts[side] != prior + 1 || counts[1 - side] != other
                || result != prior + (patched ? 11 : 1)) {
            throw new AssertionError("Branch was evaluated incorrectly");
        }
        cases++;
    }

    private void parse(boolean left, String input, Integer value, long base, int rate) {
        String unused = value == null ? "9" : "bad";
        int[] audit = {0, 0, 0};
        boolean escapes = value == null && !patched;
        try {
            long result = Joins.parse(left, left ? input : unused, left ? unused : input, base, rate, audit);
            if (escapes || result != base + (long) rate * (value == null ? -1 : value)) {
                throw new AssertionError("Lost a pending argument");
            }
        } catch (NumberFormatException failure) {
            if (!escapes) throw failure;
        }
        if (audit[0] != 1 || audit[1] != (patched ? 1 : 0) || audit[2] != (escapes ? 0 : 1)) {
            throw new AssertionError("Incorrect prefix, cleanup or continuation count");
        }
        cases++;
    }

    private void references() {
        for (int bits = 0; bits < 4; bits++) {
            boolean first = (bits & 1) != 0;
            boolean second = (bits & 2) != 0;
            String result = Joins.pick(first, second, " A ", " B ", " C ");
            String expected = new String[]{" C ", " A ", " B ", " A "}[bits];
            if (!result.equals(patched ? expected.trim() : expected)) {
                throw new AssertionError("Nested conditional chose the wrong local");
            }
            cases++;
        }
    }

    private void buffer(boolean left, String input, Integer capacity) {
        String unused = capacity == null ? "3" : "bad";
        try {
            StringBuilder buffer = Joins.buffer(left, left ? input : unused, left ? unused : input);
            if ((capacity == null && !patched) || buffer.capacity() != (capacity == null ? 8 : capacity)
                    || buffer.length() != 0) {
                throw new AssertionError("Unexpected constructor result");
            }
        } catch (NumberFormatException failure) {
            if (capacity != null || patched) throw failure;
        } catch (NegativeArraySizeException failure) {
            if (capacity == null || capacity >= 0) throw failure;
        }
        cases++;
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        JoinCheck test = new JoinCheck("patched".equals(args[0]));
        test.references();
        long[] edges = {Long.MIN_VALUE, Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE, Long.MAX_VALUE};
        for (boolean left : new boolean[]{false, true}) {
            test.buffer(left, "0", 0);
            test.buffer(left, "25", 25);
            test.buffer(left, "-1", -1);
            test.buffer(left, "bad", null);
            test.buffer(left, null, null);
            for (long x : edges) {
                for (long y : edges) test.check(left, x, y);
                test.parse(left, "bad", null, x, -3);
                test.parse(left, null, null, x, 7);
                test.parse(left, "-2147483648", Integer.MIN_VALUE, x, 13);
            }
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 2048; i++) {
            test.check(random.nextBoolean(), random.nextLong(), random.nextLong());
            int value = random.nextInt();
            test.parse(random.nextBoolean(), Integer.toString(value), value, random.nextLong(), random.nextInt(-64, 65));
        }
        System.out.println("PASS " + args[0] + " " + test.cases + " join and stack cases");
    }
}
