package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;

import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class StackRecoveryTest {
    static final class Box {
        final Object item;
        final long id;
        final double weight;
        final int value;

        Box(int[] audit, Object item, long id, double weight, int value) {
            audit[1]++;
            this.item = item;
            this.id = id;
            this.weight = weight;
            this.value = value;
        }
    }

    static class Target {
        static int[] touch(int[] audit) {
            audit[0]++;
            return audit;
        }

        static Box nested(int[] audit, Object ref, long id, double weight, String input) {
            return new Box(touch(audit),
                    new Box(touch(audit), ref, id, weight, Integer.parseInt(input)),
                    id + 1, weight - 2, Integer.parseInt(input));
        }

        static Box escape(int[] audit, String input) {
            try {
                return new Box(touch(audit), null, 1L, 2d, Integer.parseInt(input));
            } catch (IllegalStateException failure) {
                audit[3]++;
                return null;
            }
        }
    }

    @Patch(Target.class)
    static class Rules {
        @Rule(all = true)
        static int nested(int[] audit, Object ref, long id, double weight, String input) {
            try {
                return match(Integer.parseInt(input)) + 1;
            } catch (NumberFormatException failure) {
                return -8;
            } finally {
                audit[2]++;
            }
        }

        static int escape(int[] audit, String input) {
            try {
                return match(Integer.parseInt(input));
            } catch (NumberFormatException failure) {
                throw new IllegalStateException(failure);
            } finally {
                audit[2]++;
            }
        }
    }

    private static MethodHandles.Lookup patch() throws Exception {
        byte[] output = Weaver.apply(bytes(Target.class), bytes(Rules.class));
        return MethodHandles.lookup().defineHiddenClass(output, true);
    }

    @Test
    void restoresNestedConstructorAliasesWideArgumentsAndReferences() throws Throwable {
        var lookup = patch();
        var nested = lookup.findStatic(lookup.lookupClass(), "nested",
                MethodType.methodType(Box.class, int[].class, Object.class, long.class, double.class, String.class));
        long id = Long.MAX_VALUE - 77;
        for (Object ref : new Object[]{null, new Object()}) {
            for (String input : new String[]{"17", "bad"}) {
                int[] audit = new int[4];
                Box outer = (Box) nested.invokeExact(audit, ref, id, -0.0d, input);
                Box inner = assertInstanceOf(Box.class, outer.item);
                int expected = input.equals("17") ? 18 : -8;
                assertEquals(expected, outer.value);
                assertEquals(expected, inner.value);
                assertSame(ref, inner.item);
                assertEquals(id, inner.id);
                assertEquals(id + 1, outer.id);
                assertEquals(-0.0d, inner.weight);
                assertEquals(-2.0d, outer.weight);
                assertArrayEquals(new int[]{2, 2, 2, 0}, audit);
            }
        }
    }

    @Test
    void exceptionalExitSkipsTheConstructorAndReachesTheOuterHandler() throws Throwable {
        var lookup = patch();
        var escape = lookup.findStatic(lookup.lookupClass(), "escape",
                MethodType.methodType(Box.class, int[].class, String.class));
        int[] audit = new int[4];
        assertNull((Box) escape.invokeExact(audit, "bad"));
        assertArrayEquals(new int[]{1, 0, 1, 1}, audit);
        assertEquals(42, ((Box) escape.invokeExact(audit, "42")).value);
        assertArrayEquals(new int[]{2, 1, 2, 1}, audit);
    }

    @Test
    void refusesTheUninitializedThisOfAConstructor() throws Exception {
        var constructor = ClassFile.of().parse(bytes(Target.class)).methods().stream()
                .filter(method -> method.methodName().equalsString("<init>")).findFirst().orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> StackProbe.stacks(constructor, Set.of(1)));
    }
}
