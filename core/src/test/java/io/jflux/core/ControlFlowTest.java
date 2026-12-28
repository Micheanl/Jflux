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
import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ControlFlowTest {
    static class Target {
        static int walk(int count, int x) {
            int total = 0;
            outer:
            for (int i = 0; i < count; i++) {
                int step = Math.abs(x);
                for (int j = 0; j <= i; j++) {
                    switch (j) {
                        case 0: continue;
                        case 1: total += step; break;
                        case 2: total += Integer.signum(x); break;
                        default: break outer;
                    }
                }
            }
            return total;
        }

        static int divide(int x, int divisor) {
            try {
                return Math.abs(x);
            } catch (ArithmeticException error) {
                return -9;
            }
        }

        static int parse(String text, int[] calls) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException error) {
                calls[0]++;
                return text.length();
            } finally {
                calls[1]++;
            }
        }

        static int join(boolean flag, int a, int b) {
            return Math.abs(flag ? a : b);
        }

        static int gated(boolean ready, int x) {
            if (!ready) return -1;
            if (x < 0) return -2;
            return Integer.bitCount(x);
        }

        static int twice(int x) {
            return Math.abs(x) + Math.abs(x);
        }
    }

    @Patch(Target.class)
    static class Every {
        @Rule(all = true)
        static int twice(int x) { return match(Math.abs(x)) + 3; }
    }

    @Patch(Target.class)
    static class Unspecified {
        static int twice(int x) { return match(Math.abs(x)) + 3; }
    }

    @Patch(Target.class)
    static class NoSites {
        @Rule(all = true)
        static int twice(int x) { return match(Math.negateExact(x)) + 3; }
    }

    @Patch(Target.class)
    static class Forward {
        static int walk(int count, int x) { return local(Math.abs(x)) + 2; }
        @Rule("walk")
        static int sign(int count, int x) { return match(Integer.signum(x)) * 10; }
    }

    @Patch(Target.class)
    static class Reverse {
        @Rule("walk")
        static int sign(int count, int x) { return match(Integer.signum(x)) * 10; }
        static int walk(int count, int x) { return local(Math.abs(x)) + 2; }
    }

    @Patch(Target.class)
    static class Guarded {
        static int divide(int x, int divisor) { return match(Math.abs(x)) / divisor; }
        static int parse(String text, int[] calls) { return match(Integer.parseInt(text)) + 1; }
        @Rule("parse")
        static int recover(String text, int[] calls) { return match(text.length()) * 2; }
    }

    @Patch(Target.class)
    static class Branches {
        static int join(boolean flag, int a, int b) { return match(b) + 1; }
        static int gated(boolean ready, int x) {
            when(!ready, !ready || x == 10);
            when(x < 0, x <= 0);
            return match(Integer.bitCount(x)) + 8;
        }
    }

    @Patch(Target.class)
    static class Crossing {
        static int join(boolean flag, int a, int b) { return match(Math.abs(b)) + 1; }
    }

    @Patch(Target.class)
    static class Duplicate {
        static int divide(int x, int divisor) { return match(Math.abs(x)) + 1; }
        @Rule("divide")
        static int again(int x, int divisor) { return match(Math.abs(x)) * 2; }
    }

    @Patch(Target.class)
    static class Overlap {
        static int divide(int x, int divisor) { return match(Math.abs(x)) + 1; }
        @Rule("divide")
        static int nested(int x, int divisor) { return match(x) * 2; }
    }

    private static MethodHandle patched(Class<?> rules, String name, Class<?>... args) throws Exception {
        var result = Weaver.apply(bytes(Target.class), bytes(rules));
        var lookup = MethodHandles.lookup().defineHiddenClass(result, true);
        return lookup.findStatic(lookup.lookupClass(), name, MethodType.methodType(int.class, args));
    }

    @Test
    void independentRulesRunOnEveryIterationInEitherDeclarationOrder() throws Throwable {
        for (var rules : List.of(Forward.class, Reverse.class)) {
            var walk = patched(rules, "walk", int.class, int.class);
            for (int count = -1; count <= 6; count++) {
                for (int x : new int[]{-5, 0, 3, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                    int steps = Math.clamp(count - 1, 0, 3);
                    int signs = Math.clamp(count - 2, 0, 2);
                    int expected = steps * (Math.abs(x) + 2) + signs * Integer.signum(x) * 10;
                    assertEquals(expected, (int) walk.invokeExact(count, x));
                }
            }
        }
    }

    @Test
    void injectedArithmeticStaysInsideTheOriginalTryRange() throws Throwable {
        var divide = patched(Guarded.class, "divide", int.class, int.class);
        assertEquals(4, (int) divide.invokeExact(-8, 2));
        assertEquals(-9, (int) divide.invokeExact(-8, 0));
    }

    @Test
    void finallyRunsOnceOnSuccessRecoveryAndEscapingFailure() throws Throwable {
        var parse = patched(Guarded.class, "parse", String.class, int[].class);
        int[] calls = new int[2];
        assertEquals(43, (int) parse.invokeExact("42", calls));
        assertArrayEquals(new int[]{0, 1}, calls);
        assertEquals(6, (int) parse.invokeExact("bad", calls));
        assertArrayEquals(new int[]{1, 2}, calls);
        assertThrows(NullPointerException.class, () -> parse.invoke((String) null, calls));
        assertArrayEquals(new int[]{2, 3}, calls);
    }

    @Test
    void editsOnlyTheSelectedArmBeforeTheJoinLabel() throws Throwable {
        var join = patched(Branches.class, "join", boolean.class, int.class, int.class);
        assertEquals(3, (int) join.invokeExact(true, -3, -8));
        assertEquals(7, (int) join.invokeExact(false, -3, -8));
    }

    @Test
    void multipleConditionsAndAnExpressionShareOneTemplate() throws Throwable {
        var gate = patched(Branches.class, "gated", boolean.class, int.class);
        assertEquals(-1, (int) gate.invokeExact(false, 0));
        assertEquals(-1, (int) gate.invokeExact(true, 10));
        assertEquals(-2, (int) gate.invokeExact(true, 0));
        assertEquals(11, (int) gate.invokeExact(true, 7));
    }

    @Test
    void repeatedSitesNeedExplicitOptInAndAtLeastOneMatch() throws Throwable {
        var twice = patched(Every.class, "twice", int.class);
        assertEquals(16, (int) twice.invokeExact(-5));
        for (var rules : List.of(Unspecified.class, NoSites.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(rules)));
        }
    }

    @Test
    void rejectsConflictingRulesAndPatternsWithAnExternalEntrance() {
        for (var rules : List.of(Crossing.class, Duplicate.class, Overlap.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(rules)),
                    rules.getSimpleName());
        }
    }
}
