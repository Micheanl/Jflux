package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeaverTest {
    static final class Sample {
        int calls;

        int spin(int x) {
            do {
                calls++;
            } while (x < 10);
            return x;
        }

        int narrow(int x) {
            byte value = 3;
            return value;
        }

        int ambiguous(int x) {
            int first = x + 2;
            int second = x + 2;
            return first + second;
        }

        static int compute(int x) {
            return Math.abs(x) + 1;
        }

        static long compute(long x) {
            return x + 1;
        }

        static int scale(int x) {
            int unused = x + 10;
            int total = x + 2;
            return total - unused;
        }
    }

    @Patch(Sample.class)
    static class Multiple {
        int ambiguous(int x) {
            return local(x + 2) * 2;
        }
    }

    @Patch(Sample.class)
    static class Loop {
        void spin(int x) {
            when(x >= 10, x >= 15);
        }
    }

    @Patch(Sample.class)
    static class Narrow {
        int narrow(int x) {
            return local(3) + 1000;
        }
    }

    @Patch(Sample.class)
    static class Missing {
        static int compute(int x) {
            return match(Integer.reverse(x)) + 1;
        }
    }

    @Patch(Sample.class)
    static class Arithmetic {
        static int compute(int x) {
            return match(Math.abs(x)) * 2;
        }

        static int scale(int x) {
            return local(x + 2) * 3;
        }
    }

    static byte[] bytes(Class<?> type) throws IOException {
        try (var input = Objects.requireNonNull(type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class"))) {
            return input.readAllBytes();
        }
    }

    private static void reject(Class<?> rule, String reason) {
        var error = assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Sample.class), bytes(rule)));
        assertTrue(error.getMessage().contains(reason), error::getMessage);
    }

    @Test
    void rejectsInvertedLoopPredicate() {
        reject(Loop.class, "No matching condition");
    }

    @Test
    void rejectsAmbiguousLocals() {
        reject(Multiple.class, "found 2");
    }

    @Test
    void rejectsUnprovenIntInitializers() {
        reject(Narrow.class, "typed parameter");
    }

    @Test
    void rejectsMissingCalls() {
        reject(Missing.class, "found 0");
    }

    @Test
    void rejectsUnannotatedRulesAndWrongTargets() {
        reject(Sample.class, "@Patch");
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Missing.class), bytes(Arithmetic.class)));
    }

    @Test
    void patchesExpressionsAndLocalsWithoutChangingOverloads() throws Throwable {
        byte[] output = Weaver.apply(bytes(Sample.class), bytes(Arithmetic.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var type = lookup.lookupClass();
        var intMethod = MethodType.methodType(int.class, int.class);
        var compute = lookup.findStatic(type, "compute", intMethod);
        var scale = lookup.findStatic(type, "scale", intMethod);
        var wide = lookup.findStatic(type, "compute", MethodType.methodType(long.class, long.class));

        for (int x : new int[]{Integer.MIN_VALUE, -3, 0, 7, Integer.MAX_VALUE}) {
            assertEquals((int) (Math.abs((long) x) * 2 + 1), (int) compute.invokeExact(x));
            assertEquals(2 * x - 4, (int) scale.invokeExact(x));
            assertEquals((long) x + 1, (long) wide.invokeExact((long) x));
        }
    }
}
