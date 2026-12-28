package io.jflux.examples;

import java.util.SplittableRandom;
import vendor.Edges;

public final class EdgeCheck {
    private final boolean patched;
    private int cases;

    private EdgeCheck(boolean patched) {
        this.patched = patched;
    }

    private void construct(int raw, int offset) {
        int expected = (int) Math.abs((long) raw) + (patched ? 3 : 0);
        Edges direct = new Edges(raw);
        Edges delegated = new Edges(raw, offset);
        if (direct.value != expected || delegated.value != expected || direct.offset != 0
                || delegated.offset != (int) Math.abs((long) offset)) {
            throw new AssertionError("Unexpected constructor edit for " + raw + ", " + offset);
        }
        for (Edges instance : new Edges[]{direct, delegated}) {
            if (instance.parentCalls != 1 || instance.fieldCalls != 1 || instance.sequence != 1) {
                throw new AssertionError("Initialization must run exactly once");
            }
        }
        cases++;
    }

    private void choose(boolean flag, int a, int b) {
        long selected = flag ? a : b;
        int expected = (int) Math.abs(selected) + (patched ? 1 : 0);
        if (Edges.choose(flag, a, b) != expected
                || Edges.choose(flag, (long) a, (long) b) != Math.abs(selected)) {
            throw new AssertionError("Wrong branch or overload for " + flag + ", " + a + ", " + b);
        }
        cases++;
    }

    private void sum(int n) {
        long count = Math.max(0, n);
        long expected = count * (count - 1) / (patched ? 1 : 2);
        if (Edges.sum(n) != (int) expected) throw new AssertionError("Wrong loop result for " + n);
        cases++;
    }

    private void shared(long base, boolean flag, String text, Integer value) {
        String unused = value == null ? "42" : "bad";
        int[] audit = {3};
        try {
            long actual = Edges.shared(base, flag, flag ? text : unused, flag ? unused : text, audit);
            if (!patched && value == null) throw new AssertionError("Missing parse failure");
            int doubled = value == null ? -2 : (value << 1) + (patched ? 2 : 0);
            if (actual != base + doubled) throw new AssertionError("Lost the pending long operand");
        } catch (NumberFormatException error) {
            if (patched || value != null) throw error;
        }
        if (audit[0] != (patched ? 4 : 3)) throw new AssertionError("Incorrect cleanup count");
        cases++;
    }

    private void verify(int a, int b) {
        construct(a, b);
        choose(true, a, b);
        choose(false, a, b);
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        EdgeCheck test = new EdgeCheck("patched".equals(args[0]));
        int[] values = {Integer.MIN_VALUE, -9, -1, 0, 1, 6, Integer.MAX_VALUE};
        for (int a : values) {
            for (int b : values) test.verify(a, b);
        }
        for (int n : new int[]{Integer.MIN_VALUE, -1, 0, 1, 2, 5, 46342, 65536, 65537}) test.sum(n);
        for (long base : new long[]{Long.MIN_VALUE, -(1L << 40), 1L << 40, Long.MAX_VALUE}) {
            for (boolean left : new boolean[]{true, false}) {
                for (int value : values) test.shared(base, left, Integer.toString(value), value);
                test.shared(base, left, "bad", null);
                test.shared(base, left, null, null);
            }
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 2048; i++) {
            test.verify(random.nextInt(), random.nextInt());
            test.sum(random.nextInt(-5, 256));
        }
        System.out.println("PASS " + args[0] + " " + test.cases + " constructor, incoming edge and loop cases");
    }
}
