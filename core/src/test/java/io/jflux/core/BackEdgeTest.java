package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BackEdgeTest {
    static class Target {
        static long nested(int count, long initial) {
            long total = initial;
            for (int i = 0; i < count; i++) {
                for (int j = 0; j < 6; j++) {
                    if (j == 2) continue;
                    if (j == 4) break;
                    total += i + j;
                }
            }
            return total;
        }

        static int post(int count) {
            int total = 0;
            int i = 1;
            do {
                total += i;
                i++;
            } while (i <= count);
            return total;
        }

        static int weighted(int count) {
            int total = 0;
            int factor = 1;
            int i = 0;
            while (i < count) {
                total += i * factor;
                factor++;
                i++;
            }
            return total;
        }

        static long shared(int n, long seed, int divisor) {
            long x = seed;
            for (int i = 0; i < n; i++) x += i;
            return x;
        }

        static byte narrow(int n) {
            byte x = 3;
            for (int i = 0; i < n; i++) {}
            return x;
        }
    }

    @Patch(Target.class)
    static class WideResult {
        static int narrow(int n) {
            int x = 3;
            for (int i = 0; i < n; i++) {}
            return match(x) + 1000;
        }
    }

    @Test
    void rejectsWideningAnErasedNarrowResult() {
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(WideResult.class)));
    }

    @Patch(Target.class)
    static class Captured {
        static long shared(int n, long seed, int divisor) {
            long x = seed;
            for (int i = 0; i < n; i++) x += i;
            return match(x) + x;
        }
    }

    @Patch(Target.class)
    static class Guarded {
        static long shared(int n, long seed, int divisor) {
            try {
                long x = seed;
                for (int i = 0; i < n; i++) x += i;
                return match(x) / divisor + x;
            } catch (ArithmeticException failure) {
                return -1L;
            }
        }
    }

    @Test
    void keepsWideAccumulatorAvailableAfterTheLoopAndAcrossRecovery() throws Throwable {
        for (var rule : List.of(Guarded.class, Captured.class)) {
            var lookup = MethodHandles.lookup().defineHiddenClass(Weaver.apply(bytes(Target.class), bytes(rule)), true);
            var method = lookup.findStatic(lookup.lookupClass(), "shared",
                    MethodType.methodType(long.class, int.class, long.class, int.class));
            assertEquals(rule == Guarded.class ? 15L : 20L, (long) method.invokeExact(4, 4L, 2));
            assertEquals(rule == Guarded.class ? -1L : 20L, (long) method.invokeExact(4, 4L, 0));
        }
    }

    @Patch(Target.class)
    static class Rules {
        static long nested(int count, long initial) {
            long total = initial;
            for (int i = 0; i < count; i++) {
                for (int j = 0; j < 6; j++) {
                    if (j == 2) continue;
                    if (j == 4) break;
                    total += i + j;
                }
            }
            return match(total) + 3L;
        }

        static int post(int count) {
            int total = 0;
            int i = 1;
            do {
                total += i;
                i++;
            } while (i <= count);
            return match(total) + 3;
        }

        static int weighted(int count) {
            int total = 0;
            int factor = 1;
            int i = 0;
            while (i < count) {
                total += i * factor;
                factor++;
                i++;
            }
            return match(total) + 3;
        }
    }

    @Patch(Target.class)
    static class WrongStep {
        static int weighted(int count) {
            int total = 0;
            int factor = 1;
            int i = 0;
            while (i < count) {
                total += i * factor;
                factor += 2;
                i++;
            }
            return match(total) + 3;
        }
    }

    @Patch(Target.class)
    static class WrongSlot {
        static int weighted(int count) {
            int total = 0;
            int factor = 1;
            int i = 0;
            while (i < count) {
                total += i * factor;
                total++;
                i++;
            }
            return match(total) + 3;
        }
    }

    @Test
    void appliesTheEditOnceAfterEachLoopExits() throws Throwable {
        byte[] output = Weaver.apply(bytes(Target.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var type = lookup.lookupClass();
        var nested = lookup.findStatic(type, "nested", MethodType.methodType(long.class, int.class, long.class));
        var unary = MethodType.methodType(int.class, int.class);
        var post = lookup.findStatic(type, "post", unary);
        var weighted = lookup.findStatic(type, "weighted", unary);
        for (int count = -2; count <= 64; count++) {
            int n = Math.max(0, count);
            int trips = Math.max(1, count);
            long initial = Long.MAX_VALUE - 5;
            long sum = initial + 3L * n * (n - 1) / 2 + 4L * n;
            assertEquals(sum + 3, (long) nested.invokeExact(count, initial));
            assertEquals(trips * (trips + 1) / 2 + 3, (int) post.invokeExact(count));
            assertEquals(n * (n - 1) * (n + 1) / 3 + 3, (int) weighted.invokeExact(count));
        }
    }

    @Test
    void matchesBothSlotAndStepOfEachIncrement() {
        for (var rule : List.of(WrongSlot.class, WrongStep.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(rule)),
                    rule.getSimpleName());
        }
    }
}
