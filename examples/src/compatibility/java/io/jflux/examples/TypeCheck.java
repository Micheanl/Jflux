package io.jflux.examples;

import java.util.SplittableRandom;
import vendor.Types;

public final class TypeCheck {
    private final boolean patched;
    private final Types target = new Types();

    private TypeCheck(boolean patched) {
        this.patched = patched;
    }

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    private void primitives(int x, long y, float scale, double price) {
        boolean flag = x >= 0;
        check(Types.adjust(flag) == (flag ^ patched), "boolean");
        check(Types.adjust((byte) x) == (byte) (patched ? x + 1 : x), "byte");
        check(Types.adjust((short) x) == (short) (patched ? x - 2 : x), "short");
        check(Types.adjust((char) x) == (char) (patched ? x + 3 : x), "char");
        check(Types.adjust(x) == (patched ? x << 2 : x), "int");
        check(Types.adjust(y, x, 3L) == (patched ? 3L * y + 3L * x : y + x), "long");
        check(Float.compare(Types.adjust(scale), patched ? scale / 2 : scale) == 0, "float");
        long count = y & 255;
        double expected = count * price;
        if (patched) expected *= scale;
        int before = target.calls;
        double actual = target.total(count, price, scale, x);
        check(Double.compare(actual, expected + x) == 0 && target.calls == before + 1, "double");
        check(Types.accepts(x, x) != patched, "equal");
        check(Types.accepts(x, (int) y) == (patched ? x > (int) y : x >= (int) y), "compare");
    }

    private void references() {
        check(Types.label("  JFlux ", "!").equals(patched ? "JFlux!" : "JFlux"), "String");
        String name = new String("unchanged");
        check(Types.label(name, "") == name, "reference identity");
        String[] original = {name, null};
        Object[] copy = Types.copy(original);
        check((copy != original) == patched && copy.getClass() == String[].class
                && copy.length == 2 && copy[0] == name && copy[1] == null, "array identity");
        Types object = new Types();
        check(Types.update(3, object) == object && object.calls == (patched ? 3 : 0), "custom reference");
        try {
            Types.label(null, "!");
            throw new AssertionError("Expected null receiver failure");
        } catch (NullPointerException expected) {
            check(target.calls == 0, "unrelated calls");
        }
        try {
            target.total(-1, 2, 3, 4);
            throw new AssertionError("Expected negative count failure");
        } catch (IllegalArgumentException expected) {
            check("negative count".equals(expected.getMessage()) && target.calls == 1, "exception");
        }
    }

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("original|patched")) {
            throw new IllegalArgumentException("Expected original or patched");
        }
        TypeCheck test = new TypeCheck("patched".equals(args[0]));
        test.references();
        int[] edges = {Integer.MIN_VALUE, -32768, -128, -1, 0, 1, 127, 32767, 65535, Integer.MAX_VALUE};
        double[] prices = {-0.0, 0.0, Double.MIN_VALUE, Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NaN};
        for (int x : edges) {
            for (double price : prices) test.primitives(x, Long.MAX_VALUE, (float) price, price);
        }
        SplittableRandom random = new SplittableRandom(25);
        for (int i = 0; i < 10000; i++) {
            test.primitives(random.nextInt(), random.nextLong(), Float.intBitsToFloat(random.nextInt()),
                    Double.longBitsToDouble(random.nextLong()));
        }
        System.out.println("PASS " + args[0] + " " + (10000 + edges.length * prices.length)
                + " numeric inputs plus reference, array and exception checks");
    }
}
