package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.index;
import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoopTest {
    static final class Target {
        static int sum(int count, int cap) {
            int total = 0;
            int[] guard = {0};
            for (int i = 0; i < count; i++) {
                if (++guard[0] > 32) throw new AssertionError("for did not terminate");
                total += Math.abs(i);
            }
            return total;
        }

        static int pre(int count, int cap, boolean enabled) {
            int visits = 0;
            while (count > 0) {
                if (++visits > 32) throw new AssertionError("while did not terminate");
                count--;
            }
            return visits;
        }

        static int post(int count, int cap) {
            int visits = 0;
            do {
                if (++visits > 32) throw new AssertionError("do-while did not terminate");
                count--;
            } while (count > 0);
            return visits;
        }

        static int plain(int x, int count) {
            int value = x + 1;
            return value < count ? value : 0;
        }

        static int repeated(int count) {
            int total = 0;
            for (int i = 0; i < count; i++) total += i;
            for (int j = 0; j < count; j++) total -= j;
            return total;
        }
    }

    @Patch(Target.class)
    static class Rules {
        static int sum(int count, int cap) {
            when(index() < count, index() < count && index() < cap);
            return match(Math.abs(index())) + 2;
        }

        static void pre(int count, int cap, boolean enabled) {
            when(count > 0, count > cap && enabled);
        }

        static void post(int count, int cap) {
            when(count > 0, count >= cap);
        }
    }

    @Patch(Target.class)
    static class Missing {
        static void plain(int x, int count) {
            when(index() < count, index() <= count);
        }
    }

    @Patch(Target.class)
    static class Ambiguous {
        static void repeated(int count) {
            when(index() < count, index() <= count);
        }
    }

    private static MethodHandle patched(String method, Class<?>... args) throws Exception {
        byte[] output = Weaver.apply(bytes(Target.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        return lookup.findStatic(lookup.lookupClass(), method, MethodType.methodType(int.class, args));
    }

    @Test
    void bindsTheCounterInBothTheGuardAndTheBody() throws Throwable {
        var sum = patched("sum", int.class, int.class);
        for (int count = -2; count <= 10; count++) {
            for (int cap = -2; cap <= 10; cap++) {
                int n = Math.max(0, Math.min(count, cap));
                assertEquals(n * (n + 3) / 2, (int) sum.invokeExact(count, cap));
            }
        }
    }

    @Test
    void distinguishesEntryTestsFromBackEdgesAtEqualityAndZeroTrips() throws Throwable {
        var pre = patched("pre", int.class, int.class, boolean.class);
        var post = patched("post", int.class, int.class);
        for (int count = -2; count <= 10; count++) {
            for (int cap = -2; cap <= 10; cap++) {
                assertEquals(0, (int) pre.invokeExact(count, cap, false));
                assertEquals(Math.max(0, count - cap), (int) pre.invokeExact(count, cap, true));
                assertEquals(Math.max(1, count - cap + 1), (int) post.invokeExact(count, cap));
            }
        }
    }

    @Test
    void rejectsNonCountersAndAmbiguousLoops() {
        for (var rule : List.of(Missing.class, Ambiguous.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(rule)),
                    rule.getSimpleName());
        }
    }
}
