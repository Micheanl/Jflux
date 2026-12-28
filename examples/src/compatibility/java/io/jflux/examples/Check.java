package io.jflux.examples;

import java.util.SplittableRandom;
import vendor.Combat;

public final class Check {
    private final int bias;
    private final boolean patched;
    private final Combat target;
    private int calls;

    private Check(int bias, boolean patched) {
        this.bias = bias;
        this.patched = patched;
        target = new Combat(bias);
    }

    private int damage(int x) {
        return bias ^ x ^ (int) (Integer.toUnsignedLong(x) / 65536);
    }

    private int defense(int x) {
        int scaled = patched ? 2 * damage(x) + 6 : damage(x) + 3;
        return (scaled ^ 23130) - 2;
    }

    private int reward(int x) {
        return x + (x > (patched ? 14 : 9) ? 1 : -1);
    }

    private void expect(String method, long x, long expected, long actual, int delta) {
        calls += delta;
        if (actual != expected || target.calls != calls) {
            throw new AssertionError(method + "(" + x + ") bias=" + bias + " expected=" + expected
                    + " actual=" + actual + " expectedCalls=" + calls + " actualCalls=" + target.calls);
        }
    }

    private void verify(int x) {
        int base = damage(x);
        int hit = patched ? 2 * base + 7 : base - 3;
        expect("attack", x, hit, target.attack(x), 1);
        expect("defend", x, defense(x), target.defend(x), 1);
        expect("reward", x, reward(x), target.reward(x), 0);
        expect("combo", x, reward(defense(hit)), target.combo(x), 2);
        expect("preview", x, base, target.preview(x), 1);
        expect("baseDamage", x, base, target.baseDamage(x), 1);
        long wide = (long) x << 32;
        expect("attack(long)", wide, wide - 3, target.attack(wide), 0);
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        boolean patched = !args[0].equals("original");
        Check[] cases = {new Check(0, patched), new Check(-1, patched),
                new Check(Integer.MIN_VALUE, patched), new Check(0x12345678, patched)};
        int[] edges = {Integer.MIN_VALUE, Integer.MAX_VALUE, -1, 0, 1, 9, 10, 11, 14, 15, 16, 65535, 65536};
        for (int x : edges) {
            for (Check c : cases) {
                c.verify(x);
            }
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 100000; i++) {
            cases[i % cases.length].verify(random.nextInt());
        }
        System.out.println("PASS " + args[0] + " " + (100000 + edges.length * cases.length) + " cases");
    }
}
