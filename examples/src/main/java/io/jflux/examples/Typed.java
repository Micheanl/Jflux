package io.jflux.examples;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;

import io.jflux.api.Patch;
import vendor.Types;

@Patch(Types.class)
final class Typed {
    static boolean adjust(boolean x) { return !match(x); }
    static byte adjust(byte x) { return (byte) (match(x) + 1); }
    static short adjust(short x) { return (short) (match(x) - 2); }
    static char adjust(char x) { return (char) (match(x) + 3); }
    static int adjust(int x) { return match(x) * 4; }
    static float adjust(float x) { return match(x) * 0.5f; }

    static long adjust(long left, long right, long factor) {
        return local(left + right) * factor;
    }

    static double total(Types self, long count, double price, double rate, int fee) {
        return match(self.subtotal(count, price)) * rate;
    }

    static String label(String text, String suffix) {
        return local(text.trim()).concat(suffix);
    }

    static Object[] copy(Object[] values) {
        return match(values).clone();
    }

    static Types update(int delta, Types value) {
        return match(value).add(delta);
    }

    static void accepts(int score, int minimum) {
        when(score >= minimum, score > minimum);
    }
}
