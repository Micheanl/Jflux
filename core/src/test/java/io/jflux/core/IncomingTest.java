package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class IncomingTest {
    static class Target {
        static int choose(boolean flag, int a, int b) {
            return Math.abs(flag ? a : b);
        }

        static long choose(boolean flag, long a, long b) {
            return Math.abs(flag ? a : b);
        }

        static int store(boolean flag, int a, int b) {
            int selected = flag ? a : b;
            return selected - 7;
        }

        static Object mixed(boolean flag, Object a, List<?> b) {
            Object selected = flag ? a : b;
            return selected;
        }

        static String label(boolean flag, String a, String b) {
            String selected = flag ? a : b;
            return selected;
        }

        static long prefix(long base, int[] audit) {
            return base + ++audit[0];
        }

        static String select(String text, int[] audit) {
            audit[1]++;
            if ("abort".equals(text)) throw new NumberFormatException("outside");
            return text;
        }

        static long parse(long base, boolean flag, String a, String b, int[] audit) {
            return prefix(base, audit) + Integer.parseInt(flag ? select(a, audit) : b) * 2;
        }
    }

    @Patch(Target.class)
    static class Shared {
        @Rule(incoming = true)
        static int choose(boolean flag, int a, int b) {
            return match(Math.abs(b)) + 1;
        }

        @Rule(incoming = true)
        static int store(boolean flag, int a, int b) {
            return local(b) * 3;
        }

        @Rule(incoming = true)
        static String label(boolean flag, String a, String b) {
            return local(b).trim();
        }
    }

    @Patch(Target.class)
    static class Guarded {
        @Rule(incoming = true)
        static int parse(long base, boolean flag, String a, String b, int[] audit) {
            try {
                return match(Integer.parseInt(b)) + 1;
            } catch (NumberFormatException error) {
                return -1;
            } finally {
                audit[2]++;
            }
        }
    }

    @Patch(Target.class)
    static class GuardedStore {
        @Rule(incoming = true)
        static int store(boolean flag, int a, int b) {
            try {
                return local(b) / a;
            } catch (ArithmeticException failure) {
                return 10;
            }
        }
    }

    @Test
    void guardsEveryPathToTheSharedStore() throws Throwable {
        var lookup = patch(GuardedStore.class);
        var store = lookup.findStatic(lookup.lookupClass(), "store",
                MethodType.methodType(int.class, boolean.class, int.class, int.class));
        for (boolean left : new boolean[]{true, false}) {
            assertEquals(left ? -6 : -3, (int) store.invokeExact(left, 2, 8));
            assertEquals(3, (int) store.invokeExact(left, 0, 8));
        }
    }

    @Patch(Target.class)
    static class StrictCall {
        static int choose(boolean flag, int a, int b) { return match(Math.abs(b)) + 1; }
    }

    @Patch(Target.class)
    static class StrictStore {
        static int store(boolean flag, int a, int b) { return local(b) * 3; }
    }

    @Patch(Target.class)
    static class StrictGuard {
        static int parse(long base, boolean flag, String a, String b, int[] audit) {
            try {
                return match(Integer.parseInt(b)) + 1;
            } catch (NumberFormatException error) {
                return -1;
            }
        }
    }

    @Patch(Target.class)
    static class NarrowReceiver {
        @Rule(incoming = true)
        static List<?> mixed(boolean flag, Object a, List<?> b) {
            return local(b).subList(0, 0);
        }
    }

    @Test
    void rejectsInterfaceCallsOnAnObjectFromAnotherArm() {
        assertThrows(IllegalArgumentException.class, () -> patch(NarrowReceiver.class));
    }

    private static MethodHandles.Lookup patch(Class<?> rule) throws Exception {
        byte[] output = Weaver.apply(bytes(Target.class), bytes(rule));
        return MethodHandles.lookup().defineHiddenClass(output, true);
    }

    private static MethodHandle parser() throws Exception {
        var lookup = patch(Guarded.class);
        return lookup.findStatic(lookup.lookupClass(), "parse",
                MethodType.methodType(long.class, long.class, boolean.class, String.class, String.class, int[].class));
    }

    @Test
    void sharedCallAndStoreApplyOnceOnEveryEntryWithoutAffectingTheOverload() throws Throwable {
        var lookup = patch(Shared.class);
        var type = lookup.lookupClass();
        var shape = MethodType.methodType(int.class, boolean.class, int.class, int.class);
        var choose = lookup.findStatic(type, "choose", shape);
        var store = lookup.findStatic(type, "store", shape);
        var label = lookup.findStatic(type, "label",
                MethodType.methodType(String.class, boolean.class, String.class, String.class));
        var wide = lookup.findStatic(type, "choose",
                MethodType.methodType(long.class, boolean.class, long.class, long.class));
        for (boolean left : new boolean[]{true, false}) {
            assertEquals(left ? 6 : 9, (int) choose.invokeExact(left, -5, 8));
            assertEquals(left ? -22 : 17, (int) store.invokeExact(left, -5, 8));
            assertEquals(left ? "a" : "b", (String) label.invokeExact(left, " a ", " b "));
            assertEquals(left ? 5L : 8L, (long) wide.invokeExact(left, -5L, 8L));
        }
    }

    @Test
    void bothEntriesPreserveWidePrefixAndRunCleanupExactlyOnce() throws Throwable {
        var parse = parser();
        long base = 1L << 43;
        for (boolean left : new boolean[]{true, false}) {
            for (String input : new String[]{"17", "bad", null}) {
                String a = left ? input : "abort";
                String b = left ? "unused" : input;
                int[] audit = new int[3];
                long expected = base + ("17".equals(input) ? 37 : -1);
                assertEquals(expected, (long) parse.invokeExact(base, left, a, b, audit));
                assertArrayEquals(new int[]{1, left ? 1 : 0, 1}, audit);
            }
        }
    }

    @Test
    void doesNotExtendProtectionToTheIncomingBranch() throws Throwable {
        var parse = parser();
        int[] audit = new int[3];
        var failure = assertThrows(NumberFormatException.class, () -> parse.invoke(1L, true, "abort", "9", audit));
        assertEquals("outside", failure.getMessage());
        assertArrayEquals(new int[]{1, 1, 0}, audit);
    }

    @Test
    void rejectsIncomingEdgesWithoutOptIn() {
        for (var rule : List.of(StrictCall.class, StrictStore.class, StrictGuard.class)) {
            assertThrows(IllegalArgumentException.class, () -> patch(rule), rule.getSimpleName());
        }
    }
}
