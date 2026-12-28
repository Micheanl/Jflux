package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class JoinTest {
    static class Target {
        static int inner(boolean outer, boolean inner, int a, int b, int c) {
            return outer ? c : (inner ? a : b);
        }

        static int full(boolean first, boolean second, int a, int b, int c) {
            return Math.abs(first ? a : second ? b : c);
        }

        static int wide(boolean flag, int a, int b, long w, double v) {
            return Math.abs(flag ? a : b) + 7;
        }

        static String trim(boolean flag, String a, String b) {
            String value = flag ? a : b;
            return value;
        }

        static byte tiny(boolean choose, byte x, byte y) {
            return choose ? x : y;
        }

        static Object[] copy(boolean choose, Object[] x, String[] y) {
            return choose ? x : y;
        }

        static String nullable(boolean choose, String x) {
            return choose ? x : null;
        }
    }

    @Patch(Target.class)
    static class Edits {
        static int inner(boolean outer, boolean inner, int a, int b, int c) {
            return match(inner ? a : b) + 10;
        }

        static int full(boolean first, boolean second, int a, int b, int c) {
            return match(Math.abs(first ? a : second ? b : c)) * 2;
        }

        static int wide(boolean flag, int a, int b, long w, double v) {
            return match(Math.abs(flag ? a : b)) + (w < v ? 1 : 2);
        }

        static String trim(boolean flag, String a, String b) {
            try {
                return local(flag ? a : b).trim();
            } catch (NullPointerException e) {
                return "fallback";
            }
        }
    }

    @Patch(Target.class)
    static class WrongEdges {
        static int full(boolean first, boolean second, int a, int b, int c) {
            return match(Math.abs(first ? (second ? a : b) : c)) * 2;
        }
    }

    @Patch(Target.class)
    static class Partial {
        static int full(boolean first, boolean second, int a, int b, int c) {
            return match(Math.abs(c)) + 1;
        }
    }

    @Patch(Target.class)
    static class Promoted {
        static int tiny(boolean choose, byte x, byte y) {
            return match(choose ? x : y) + 1000;
        }
    }

    @Patch(Target.class)
    static class References {
        static Object[] copy(boolean choose, Object[] x, String[] y) {
            return match(choose ? x : y).clone();
        }

        static String nullable(boolean choose, String x) {
            return match(choose ? x : null).trim();
        }
    }

    @Test
    void preservesArrayComponentTypeAndNullSemantics() throws Throwable {
        var output = Weaver.apply(bytes(Target.class), bytes(References.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var copy = lookup.findStatic(lookup.lookupClass(), "copy",
                MethodType.methodType(Object[].class, boolean.class, Object[].class, String[].class));
        Object[] a = {17};
        String[] b = {"value"};
        for (boolean choose : new boolean[]{true, false}) {
            Object[] actual = (Object[]) copy.invokeExact(choose, a, b);
            Object[] expected = choose ? a : b;
            assertNotSame(expected, actual);
            assertEquals(expected.getClass(), actual.getClass());
            assertArrayEquals(expected, actual);
        }
        var nullable = lookup.findStatic(lookup.lookupClass(), "nullable",
                MethodType.methodType(String.class, boolean.class, String.class));
        assertEquals("text", (String) nullable.invokeExact(true, " text "));
        assertThrows(NullPointerException.class, () -> nullable.invoke(false, " text "));
    }

    @Test
    void refusesAnImplicitlyWidenedReplacement() {
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(Promoted.class)));
    }

    @Test
    void directsOnlySelectedPathsThroughTheEdit() throws Throwable {
        var bytes = Weaver.apply(bytes(Target.class), bytes(Edits.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
        var type = lookup.lookupClass();
        var descriptor = MethodType.methodType(int.class, boolean.class, boolean.class, int.class, int.class, int.class);
        var inner = lookup.findStatic(type, "inner", descriptor);
        var full = lookup.findStatic(type, "full", descriptor);
        var wide = lookup.findStatic(type, "wide",
                MethodType.methodType(int.class, boolean.class, int.class, int.class, long.class, double.class));
        var trim = lookup.findStatic(type, "trim",
                MethodType.methodType(String.class, boolean.class, String.class, String.class));
        for (boolean first : new boolean[]{true, false}) {
            for (boolean second : new boolean[]{true, false}) {
                assertEquals(first ? -8 : second ? 5 : 13, (int) inner.invokeExact(first, second, -5, 3, -8));
                assertEquals(first ? 10 : second ? 6 : 16, (int) full.invokeExact(first, second, -5, 3, -8));
                double threshold = second ? 5.0 : Double.NaN;
                assertEquals((first ? 5 : 3) + (second ? 1 : 2) + 7, (int) wide.invokeExact(first, -5, 3, 4L, threshold));
                String text = second ? null : " test ";
                String left = first ? text : "unused";
                String right = first ? "unused" : text;
                assertEquals(second ? "fallback" : "test", (String) trim.invokeExact(first, left, right));
            }
        }
    }

    @Test
    void rejectsDifferentControlFlowAndAnIncompleteArm() {
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(WrongEdges.class)));
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(Partial.class)));
    }
}
