package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.local;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class SplitLocalTest {
    static class Target {
        static int pick(boolean flag, int a, int b) {
            int value;
            if (flag) value = a;
            else value = b;
            return value + 1;
        }

        static long scale(boolean flag, long a, long b) {
            long value;
            if (flag) value = a + 1;
            else value = b - 1;
            return value - 2;
        }

        static String text(boolean flag, String a, String b) {
            String value;
            if (flag) value = a;
            else value = b;
            return value;
        }

        static int separate(boolean flag, int a, int b) {
            int left = 0;
            int right = 0;
            if (flag) left = a;
            else right = b;
            return left + right;
        }

        static int unused(boolean flag, int a, int b) {
            int value;
            if (flag) value = a;
            else value = b;
            return 1;
        }

        static int shared(boolean outer, boolean flag, int a, int b) {
            int value;
            if (outer) value = 2;
            else if (flag) value = a;
            else value = b;
            return value;
        }
    }

    @Patch(Target.class)
    static class Edits {
        static int pick(boolean flag, int a, int b) { return local(flag ? a : b) * 3; }
        static long scale(boolean flag, long a, long b) { return local(flag ? a + 1 : b - 1) * 2L; }
        static String text(boolean flag, String a, String b) { return local(flag ? a : b).trim(); }
    }

    @Test
    void editsOnlyTheSelectedAssignmentIncludingWideAndReferenceSlots() throws Throwable {
        var bytes = Weaver.apply(bytes(Target.class), bytes(Edits.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
        var type = lookup.lookupClass();
        var pick = lookup.findStatic(type, "pick",
                MethodType.methodType(int.class, boolean.class, int.class, int.class));
        var scale = lookup.findStatic(type, "scale",
                MethodType.methodType(long.class, boolean.class, long.class, long.class));
        var text = lookup.findStatic(type, "text",
                MethodType.methodType(String.class, boolean.class, String.class, String.class));
        for (boolean flag : new boolean[]{true, false}) {
            assertEquals(flag ? 7 : 16, (int) pick.invokeExact(flag, 2, 5));
            assertEquals(flag ? 4L : 6L, (long) scale.invokeExact(flag, 2L, 5L));
            String left = flag ? " left " : null;
            String right = flag ? null : " right ";
            assertEquals(flag ? "left" : "right", (String) text.invokeExact(flag, left, right));
        }
    }

    @Patch(Target.class)
    static class Mismatched {
        static int pick(boolean flag, int a, int b) { return local(flag ? b : a) + 1; }
    }

    @Patch(Target.class)
    static class Separate {
        static int separate(boolean flag, int a, int b) { return local(flag ? a : b) + 1; }
    }

    @Patch(Target.class)
    static class Unused {
        static int unused(boolean flag, int a, int b) { return local(flag ? a : b) + 1; }
    }

    @Patch(Target.class)
    static class Shared {
        static int shared(boolean outer, boolean flag, int a, int b) { return local(flag ? a : b) + 1; }
    }

    @Test
    void rejectsSwappedOperandsDifferentSlotsMissingReadOrAnExternalJoin() {
        for (var edit : List.of(Mismatched.class, Separate.class, Unused.class, Shared.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(edit)),
                    edit.getSimpleName());
        }
    }
}
