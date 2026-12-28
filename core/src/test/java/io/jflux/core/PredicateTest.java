package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class PredicateTest {
    static class Target {
        static int either(int x, boolean y) {
            return x > 0 || y ? 1 : 0;
        }

        static boolean gate(String value, boolean bypass, boolean enabled, boolean valid) {
            return bypass || (enabled && value != null && !value.isEmpty());
        }

        static int count(int n, boolean active, boolean force) {
            int visits = 0;
            do {
                if (++visits > 20) throw new AssertionError("Did not terminate");
                n--;
            } while (active && n > 0 || n > 5);
            return visits;
        }
    }

    @Patch(Target.class)
    static class MistakenInverse {
        static void either(int x, boolean y) {
            when(x <= 0, x == 0);
        }
    }

    @Test
    void rejectsTheNegatedPrefixOfAnOrGuard() {
        assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(MistakenInverse.class)));
    }

    @Patch(Target.class)
    static class Rules {
        static void either(int x, boolean y) {
            when(x > 0 || y, x > 0 && y);
        }

        static void gate(String value, boolean bypass, boolean enabled, boolean valid) {
            when(bypass || (enabled && value != null && !value.isEmpty()),
                    (valid && bypass) || (!bypass && enabled && value != null && !value.isEmpty()));
        }

        static void count(int n, boolean active, boolean force) {
            when(active && n > 0 || n > 5, (active || force) && n > 1);
        }
    }

    @Test
    void preservesNullGuardsAndNestedShortCircuits() throws Throwable {
        var output = Weaver.apply(bytes(Target.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var gate = lookup.findStatic(lookup.lookupClass(), "gate",
                MethodType.methodType(boolean.class, String.class, boolean.class, boolean.class, boolean.class));
        var either = lookup.findStatic(lookup.lookupClass(), "either",
                MethodType.methodType(int.class, int.class, boolean.class));
        var count = lookup.findStatic(lookup.lookupClass(), "count",
                MethodType.methodType(int.class, int.class, boolean.class, boolean.class));
        for (int bits = 0; bits < 8; bits++) {
            boolean bypass = (bits & 1) != 0;
            boolean enabled = (bits & 2) != 0;
            boolean valid = (bits & 4) != 0;
            for (String text : new String[]{null, "", "value"}) {
                boolean expected = bypass ? valid : enabled && text != null && text.length() > 0;
                assertEquals(expected, (boolean) gate.invokeExact(text, bypass, enabled, valid));
            }
            for (int n = -2; n < 10; n++) {
                assertEquals(n > 0 && enabled ? 1 : 0, (int) either.invokeExact(n, enabled));
                int expected = enabled || valid ? Math.max(1, n - 1) : 1;
                assertEquals(expected, (int) count.invokeExact(n, enabled, valid));
            }
        }
    }
}
