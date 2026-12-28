package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static io.jflux.api.Edit.index;
import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class HandlerTest {
    static class Target {
        static int repeated(int value, int[] audit) {
            return 12 / value + 12 / value;
        }

        static long wide(long[] state, String text, int divisor) {
            return state[0]++ + Integer.parseInt(text) * 2;
        }

        static int counted(int n, int[] audit) {
            int total = 0;
            for (int i = 0; i < n; i++) total += Math.abs(i);
            return total;
        }

        static int fail(int value, int[] audit) {
            return 8 / value;
        }

        static StringBuilder construct(String text) {
            return new StringBuilder(Integer.parseInt(text));
        }
    }

    @Patch(Target.class)
    static class Rules {
        @Rule(all = true)
        static int repeated(int value, int[] audit) {
            try {
                return match(12 / value);
            } catch (ArithmeticException ex) {
                return 5;
            } finally {
                audit[0]++;
            }
        }

        static int wide(long[] state, String text, int divisor) {
            try {
                return match(Integer.parseInt(text)) / divisor;
            } catch (NumberFormatException | ArithmeticException ex) {
                return ex instanceof NumberFormatException ? 10 : 20;
            } finally {
                state[1]++;
            }
        }

        static int fail(int value, int[] audit) {
            try {
                return match(8 / value);
            } catch (ArithmeticException ex) {
                throw new IllegalStateException("rethrow", ex);
            } finally {
                audit[0]++;
            }
        }
    }

    @Patch(Target.class)
    static class Loop {
        static int counted(int n, int[] audit) {
            try {
                return match(Math.abs(index())) + index();
            } finally {
                audit[0] += index();
            }
        }
    }

    @Patch(Target.class)
    static class Uninitialized {
        static int construct(String text) {
            try {
                return match(Integer.parseInt(text));
            } catch (NumberFormatException ex) {
                return 0;
            }
        }
    }

    private static MethodHandles.Lookup patch(Class<?> rule) throws Exception {
        var patched = Weaver.apply(bytes(Target.class), bytes(rule));
        return MethodHandles.lookup().defineHiddenClass(patched, true);
    }

    @Test
    void remapsDistinctHandlersAndLiveStackValuesAtEachSite() throws Throwable {
        var lookup = patch(Rules.class);
        var method = lookup.findStatic(lookup.lookupClass(), "repeated",
                MethodType.methodType(int.class, int.class, int[].class));
        for (int n = -16; n <= 16; n++) {
            int[] calls = {0};
            int value = (int) method.invokeExact(n, calls);
            assertEquals(n == 0 ? 10 : 2 * (12 / n), value);
            assertEquals(2, calls[0]);
        }
    }

    @Test
    void preservesWideOperandWithoutReevaluatingIt() throws Throwable {
        var lookup = patch(Rules.class);
        var method = lookup.findStatic(lookup.lookupClass(), "wide",
                MethodType.methodType(long.class, long[].class, String.class, int.class));
        long[] state = {1L << 40, 0};
        assertEquals((1L << 40) + 6, (long) method.invokeExact(state, "9", 3));
        assertEquals((1L << 40) + 21, (long) method.invokeExact(state, "bad", 1));
        assertEquals((1L << 40) + 42, (long) method.invokeExact(state, "9", 0));
        assertArrayEquals(new long[]{(1L << 40) + 3, 3}, state);
    }

    @Test
    void rethrowsWithCauseAfterRunningCleanup() throws Throwable {
        var lookup = patch(Rules.class);
        var method = lookup.findStatic(lookup.lookupClass(), "fail",
                MethodType.methodType(int.class, int.class, int[].class));
        int[] audit = {0};
        assertEquals(4, (int) method.invokeExact(2, audit));
        var failure = assertThrows(IllegalStateException.class, () -> method.invoke(0, audit));
        assertInstanceOf(ArithmeticException.class, failure.getCause());
        assertEquals(2, audit[0]);
    }

    @Test
    void keepsCounterBoundToTargetSlotInTryAndFinally() throws Throwable {
        var lookup = patch(Loop.class);
        var method = lookup.findStatic(lookup.lookupClass(), "counted",
                MethodType.methodType(int.class, int.class, int[].class));
        int[] audit = {0};
        assertEquals(30, (int) method.invokeExact(6, audit));
        assertEquals(15, audit[0]);
    }

    @Test
    void restoresPendingConstructorReceiverWithoutReallocating() throws Throwable {
        var lookup = patch(Uninitialized.class);
        var construct = lookup.findStatic(lookup.lookupClass(), "construct",
                MethodType.methodType(StringBuilder.class, String.class));
        assertEquals(12, ((StringBuilder) construct.invokeExact("12")).capacity());
        assertEquals(0, ((StringBuilder) construct.invokeExact("invalid")).capacity());
        assertThrows(NegativeArraySizeException.class, () -> construct.invoke("-1"));
    }
}
