package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.function.IntPredicate;

import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ComparisonTest {
    static final class Sample {
        static int a(int x) { return x >= 10 ? 1 : 0; }
        static int b(int x) { return x == 0 ? 1 : 0; }
        static int c(int x) { return x != 0 ? 1 : 0; }
        static int d(int x) { return x > 1 ? 1 : 0; }
        static int e(int x) { return x < -2 ? 1 : 0; }
        static int f(int x) { return x <= -5 ? 1 : 0; }
    }

    @Patch(Sample.class)
    static class Rules {
        static void a(int x) { when(x >= 10, x < 0); }
        static void b(int x) { when(x == 0, x != 13); }
        static void c(int x) { when(x != 0, x >= -12); }
        static void d(int x) { when(x > 1, x == 0); }
        static void e(int x) { when(x < -2, x <= 5); }
        static void f(int x) { when(x <= -5, x > -1); }
    }

    @Test
    void changesAllSixComparisonsIncludingZeroThresholds() throws Throwable {
        var output = Weaver.apply(bytes(Sample.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var signature = MethodType.methodType(int.class, int.class);
        List<IntPredicate> expected = List.of(x -> x < 0, x -> x != 13, x -> x >= -12,
                x -> x == 0, x -> x <= 5, x -> x > -1);
        for (int i = 0; i < expected.size(); i++) {
            String name = String.valueOf((char) ('a' + i));
            var method = lookup.findStatic(lookup.lookupClass(), name, signature);
            for (int x = -100; x <= 100; x++) {
                assertEquals(expected.get(i).test(x) ? 1 : 0, (int) method.invokeExact(x), name + "(" + x + ")");
            }
        }
    }

    static final class Typed {
        static long wide(long x, double y, int n, long limit) { return x >= limit ? x : limit; }
        static int narrow(byte b, short s, char c) { return b < s ? 1 : -1; }
        static boolean smaller(float x, float y) { return x < y; }
        static boolean mixed(long n, float x, double y) { return x >= y; }
        static Object select(Object x, Object y) { return x == y ? x : y; }
        static boolean same(Object[] x, Object[] y) { return x != null; }
        static int invert(long x, double y, boolean flag) { return flag ? 1 : 0; }
        static int direct(boolean flag, boolean other) { return !flag ? 2 : 3; }
    }

    @Patch(Typed.class)
    static class TypedRules {
        static void wide(long x, double y, int n, long limit) { when(x >= limit, n >= limit); }
        static void narrow(byte b, short s, char c) { when(b < s, c >= s); }
        static void smaller(float x, float y) { when(x < y, x > 0.5f); }
        static void mixed(long n, float x, double y) { when(x >= y, y < x); }
        static void select(Object x, Object y) { when(x == y, x != null); }
        static void same(Object[] x, Object[] y) { when(x != null, x == y); }
        static void invert(long x, double y, boolean flag) { when(flag, !flag); }
        static void direct(boolean flag, boolean other) { when(!flag, other); }
    }

    private static MethodHandles.Lookup patched() throws Exception {
        byte[] bytes = Weaver.apply(bytes(Typed.class), bytes(TypedRules.class));
        return MethodHandles.lookup().defineHiddenClass(bytes, true);
    }

    @Test
    void comparesWideAndNarrowParametersAndInvertsBooleanValues() throws Throwable {
        var lookup = patched();
        var type = lookup.lookupClass();
        var wide = lookup.findStatic(type, "wide",
                MethodType.methodType(long.class, long.class, double.class, int.class, long.class));
        var narrow = lookup.findStatic(type, "narrow",
                MethodType.methodType(int.class, byte.class, short.class, char.class));
        var invert = lookup.findStatic(type, "invert",
                MethodType.methodType(int.class, long.class, double.class, boolean.class));
        var direct = lookup.findStatic(type, "direct", MethodType.methodType(int.class, boolean.class, boolean.class));
        assertEquals(Long.MAX_VALUE, (long) wide.invokeExact(Long.MAX_VALUE, 1d, 8, 8L));
        assertEquals(9L, (long) wide.invokeExact(Long.MAX_VALUE, 1d, 8, 9L));
        assertEquals(1, (int) narrow.invokeExact((byte) 0, (short) -1, Character.MAX_VALUE));
        assertEquals(-1, (int) narrow.invokeExact(Byte.MIN_VALUE, Short.MAX_VALUE, (char) 0));
        for (boolean value : new boolean[]{true, false}) {
            assertEquals(value ? 0 : 1, (int) invert.invokeExact(1L, 3d, value));
            assertEquals(value ? 2 : 3, (int) direct.invokeExact(value, value));
        }
    }

    @Test
    void preservesJavaNaNSemanticsWhenTheComparisonDirectionChanges() throws Throwable {
        var lookup = patched();
        var type = lookup.lookupClass();
        var smaller = lookup.findStatic(type, "smaller", MethodType.methodType(boolean.class, float.class, float.class));
        var mixed = lookup.findStatic(type, "mixed",
                MethodType.methodType(boolean.class, long.class, float.class, double.class));
        for (float x : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, -0f, 0f, 0.5f, 1f, Float.POSITIVE_INFINITY}) {
            assertEquals(x > 0.5f, (boolean) smaller.invokeExact(x, 1f));
            for (double y : new double[]{Double.NaN, -0d, 0d, 0.5d, Math.nextUp(0.5d), Double.POSITIVE_INFINITY}) {
                assertEquals(y < x, (boolean) mixed.invokeExact(5L, x, y));
            }
        }
    }

    @Test
    void switchesBetweenIdentityAndNullChecksWithoutCallingEquals() throws Throwable {
        var lookup = patched();
        var type = lookup.lookupClass();
        var select = lookup.findStatic(type, "select", MethodType.methodType(Object.class, Object.class, Object.class));
        var same = lookup.findStatic(type, "same", MethodType.methodType(boolean.class, Object[].class, Object[].class));
        Object x = new String("same");
        Object y = new String("same");
        assertSame(x, (Object) select.invokeExact(x, y));
        assertSame(y, (Object) select.invokeExact((Object) null, y));
        Object[][] arrays = {null, new Object[0], new Object[0]};
        for (Object[] first : arrays) {
            for (Object[] second : arrays) {
                assertEquals(first == second, (boolean) same.invokeExact(first, second));
            }
        }
    }

    @Patch(Typed.class)
    static class WrongSlot {
        static void wide(long x, double y, int n, long limit) { when(limit >= x, x < limit); }
    }

    @Patch(Typed.class)
    static class WrongNaN {
        static void mixed(long n, float x, double y) { when(!(x < y), x != y); }
    }

    @Patch(Typed.class)
    static class Compound {
        static void narrow(byte b, short s, char c) { when(b < s, b > s && c > s); }
    }

    @Test
    void evaluatesBothPartsOfCompoundReplacement() throws Throwable {
        byte[] output = Weaver.apply(bytes(Typed.class), bytes(Compound.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var test = lookup.findStatic(lookup.lookupClass(), "narrow",
                MethodType.methodType(int.class, byte.class, short.class, char.class));
        for (byte b : new byte[]{-1, 1, 3}) {
            for (char c : new char[]{0, 2}) {
                int result = (int) test.invokeExact(b, (short) 1, c);
                assertEquals(b > 1 && c > 1 ? 1 : -1, result);
            }
        }
    }

    @Test
    void rejectsWrongSlotsAndDifferentNaNHandling() {
        for (var rule : List.of(WrongSlot.class, WrongNaN.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Typed.class), bytes(rule)));
        }
    }
}
