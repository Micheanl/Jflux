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
}
