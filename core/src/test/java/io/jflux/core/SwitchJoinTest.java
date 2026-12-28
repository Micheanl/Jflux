package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SwitchJoinTest {
    static class Target {
        static int dense(int key, boolean pick, int a, int b) {
            return Math.abs(switch (key) {
                case 1, 2 -> a;
                case 3 -> pick ? a : b;
                case 4 -> b;
                default -> key;
            }) - 7;
        }

        static int sparse(int key, int a, int b) {
            int selected = switch (key) {
                case -1000, 20000 -> a;
                case 7 -> b;
                default -> key;
            };
            return selected - 4;
        }
    }

    @Patch(Target.class)
    static class Rules {
        static int dense(int key, boolean pick, int a, int b) {
            return match(Math.abs(switch (key) {
                case 1, 2 -> a;
                case 3 -> pick ? a : b;
                case 4 -> b;
                default -> key;
            })) * 3;
        }

        static int sparse(int key, int a, int b) {
            return local(switch (key) {
                case -1000, 20000 -> a;
                case 7 -> b;
                default -> key;
            }) * 5;
        }
    }

    @Test
    void editsTheSharedResultOfEveryTableAndLookupArm() throws Throwable {
        var output = Weaver.apply(bytes(Target.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var dense = lookup.findStatic(lookup.lookupClass(), "dense",
                MethodType.methodType(int.class, int.class, boolean.class, int.class, int.class));
        var sparse = lookup.findStatic(lookup.lookupClass(), "sparse",
                MethodType.methodType(int.class, int.class, int.class, int.class));
        for (int key : new int[]{Integer.MIN_VALUE, -1000, 0, 1, 2, 3, 4, 7, 20000, Integer.MAX_VALUE}) {
            for (boolean pick : new boolean[]{false, true}) {
                int value = key == 1 || key == 2 || key == 3 && pick ? -11 : key == 3 || key == 4 ? 17 : key;
                assertEquals(Math.abs(value) * 3 - 7, (int) dense.invokeExact(key, pick, -11, 17));
            }
            int value = key == -1000 || key == 20000 ? -11 : key == 7 ? 17 : key;
            assertEquals(value * 5 - 4, (int) sparse.invokeExact(key, -11, 17));
        }
    }

    @Patch(Target.class)
    static class DifferentKeys {
        static int sparse(int key, int a, int b) {
            return local(switch (key) {
                case -1000, 20001 -> a;
                case 7 -> b;
                default -> key;
            }) * 5;
        }
    }

    @Patch(Target.class)
    static class DifferentTargets {
        static int dense(int key, boolean pick, int a, int b) {
            return match(Math.abs(switch (key) {
                case 1, 3 -> a;
                case 2 -> pick ? a : b;
                case 4 -> b;
                default -> key;
            })) * 3;
        }
    }

    @Test
    void rejectsTheSameInstructionSequenceWithDifferentKeysOrDestinations() {
        for (var rule : List.of(DifferentKeys.class, DifferentTargets.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Target.class), bytes(rule)),
                    rule.getSimpleName());
        }
    }
}
