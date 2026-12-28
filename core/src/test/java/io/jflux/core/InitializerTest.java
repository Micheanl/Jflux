package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class InitializerTest {
    static class Values {
        static final int LIMIT = Math.abs(-7);
        static final int SAME = Math.abs(-7);
        static final String CONSTANT = "keep";
        static final String TEXT = " raw ".stripLeading();
        static int count;
        static int state;
        static {
            count++;
            if (LIMIT > 9) state = 1;
            else state = 2;
        }

        final long size = Math.abs(-11L);
        int first = 3;
        int second = 3;
        String name = " x ";
        boolean flag = true;
        final int arg;

        Values(int a) { arg = a; }
        Values(String s) { arg = s.length(); }
        Values() { this(17); }
    }

    @Patch(Values.class)
    static class Fields {
        static int LIMIT = match(Math.abs(-7)) + 4;
        static {
            when(Values.LIMIT > 9, Values.LIMIT > 12);
        }
        static String TEXT = match(" raw ".stripLeading()).trim();
        long size = match(Math.abs(-11L)) * 3;
        int second = match(3) + 5;
        String name = match(" x ").trim();
        boolean flag = !match(true);
    }

    @Patch(Values.class)
    static class Block {
        static {
            when(Values.LIMIT > 9, Values.LIMIT > 5);
            match(" raw ".stripLeading()).trim();
        }
    }

    @Patch(Values.class)
    static class Assignment {
        static int LIMIT;
        static {
            LIMIT = match(Math.abs(-7)) + 4;
        }
    }

    @Patch(Values.class)
    static class Alias {
        @Rule("<clinit>")
        static int adjust() {
            return match(Values.LIMIT) + 4;
        }
    }

    private static MethodHandles.Lookup apply(Class<?> target, Class<?> rule) throws Exception {
        var output = Weaver.apply(bytes(target), bytes(rule));
        return MethodHandles.lookup().defineHiddenClass(output, false);
    }

    @Test
    void targetsOnlyTheNamedFieldInEveryRootConstructor() throws Throwable {
        var lookup = apply(Values.class, Fields.class);
        var type = lookup.lookupClass();
        assertEquals(11, (int) lookup.findStaticGetter(type, "LIMIT", int.class).invokeExact());
        assertEquals(7, (int) lookup.findStaticGetter(type, "SAME", int.class).invokeExact());
        assertEquals("raw", (String) lookup.findStaticGetter(type, "TEXT", String.class).invokeExact());
        assertEquals(2, (int) lookup.findStaticGetter(type, "state", int.class).invokeExact());
        var noArg = lookup.findConstructor(type, MethodType.methodType(void.class));
        var withInt = lookup.findConstructor(type, MethodType.methodType(void.class, int.class));
        var withText = lookup.findConstructor(type, MethodType.methodType(void.class, String.class));
        for (int n = -64; n <= 64; n++) {
            Object value = switch (Math.floorMod(n, 3)) {
                case 0 -> noArg.invoke();
                case 1 -> withInt.invoke(n);
                default -> withText.invoke("test");
            };
            assertEquals(33L, (long) lookup.findGetter(type, "size", long.class).invoke(value));
            assertEquals(3, (int) lookup.findGetter(type, "first", int.class).invoke(value));
            assertEquals(8, (int) lookup.findGetter(type, "second", int.class).invoke(value));
            assertEquals("x", (String) lookup.findGetter(type, "name", String.class).invoke(value));
            assertFalse((boolean) lookup.findGetter(type, "flag", boolean.class).invoke(value));
            int expected = switch (Math.floorMod(n, 3)) { case 0 -> 17; case 1 -> n; default -> 4; };
            assertEquals(expected, (int) lookup.findGetter(type, "arg", int.class).invoke(value));
        }
        assertEquals(1, (int) lookup.findStaticGetter(type, "count", int.class).invokeExact());
    }

    @Test
    void editsAStaticBlockByStatementOrAlias() throws Throwable {
        for (var rule : List.of(Block.class, Alias.class, Assignment.class)) {
            var lookup = apply(Values.class, rule);
            var type = lookup.lookupClass();
            assertEquals(1, (int) lookup.findStaticGetter(type, "state", int.class).invokeExact());
            assertEquals(rule == Assignment.class ? 11 : 7,
                    (int) lookup.findStaticGetter(type, "LIMIT", int.class).invokeExact());
            assertEquals(rule == Block.class ? "raw" : "raw ",
                    (String) lookup.findStaticGetter(type, "TEXT", String.class).invokeExact());
            assertEquals(1, (int) lookup.findStaticGetter(type, "count", int.class).invokeExact());
        }
    }

    static class Repeated {
        int value = 3;
        int next = value + 1;
        boolean enabled;

        Repeated(boolean flag) {
            if (flag) enabled = true;
        }

        Repeated(int n) {
            if (n > 7) enabled = true;
        }
    }

    @Patch(Repeated.class)
    static class Combined {
        int value = match(3) + 2;
        int next = match(value + 1) + value;

        Combined(boolean flag) {
            when(flag, !flag);
        }

        Combined(int n) {
            when(n > 7, n > 10);
        }
    }

    @Patch(Repeated.class)
    static class Conflict {
        int value;

        Conflict(int n) {
            value = match(3) + 1;
            value = match(3) + 2;
        }
    }

    @Test
    void sharesCopiedDeclarationsButKeepsConstructorConditionsSeparate() throws Throwable {
        var lookup = apply(Repeated.class, Combined.class);
        var type = lookup.lookupClass();
        var flag = lookup.findConstructor(type, MethodType.methodType(void.class, boolean.class));
        var number = lookup.findConstructor(type, MethodType.methodType(void.class, int.class));
        for (Object item : new Object[]{flag.invoke(false), number.invoke(11)}) {
            assertEquals(5, (int) lookup.findGetter(type, "value", int.class).invoke(item));
            assertEquals(11, (int) lookup.findGetter(type, "next", int.class).invoke(item));
            assertTrue((boolean) lookup.findGetter(type, "enabled", boolean.class).invoke(item));
        }
        assertFalse((boolean) lookup.findGetter(type, "enabled", boolean.class).invoke(number.invoke(9)));
        assertThrows(IllegalArgumentException.class, () -> apply(Repeated.class, Conflict.class));
    }

    static class Objects {
        static final StringBuilder banner = new StringBuilder("start");
        final StringBuilder content = new StringBuilder("body");
        final int[] ids = new int[]{4, 8};
    }

    @Patch(Objects.class)
    static class Allocated {
        static StringBuilder banner = match(new StringBuilder("start")).append("!");
        StringBuilder content = match(new StringBuilder("body")).reverse();
        int[] ids = java.util.Arrays.copyOf(match(new int[]{4, 8}), 3);
    }

    @Test
    void preservesObjectAndArrayAllocationsInInitializers() throws Throwable {
        var lookup = apply(Objects.class, Allocated.class);
        var type = lookup.lookupClass();
        Object item = lookup.findConstructor(type, MethodType.methodType(void.class)).invoke();
        assertEquals("start!", lookup.findStaticGetter(type, "banner", StringBuilder.class).invoke().toString());
        assertEquals("ydob", lookup.findGetter(type, "content", StringBuilder.class).invoke(item).toString());
        assertArrayEquals(new int[]{4, 8, 0}, (int[]) lookup.findGetter(type, "ids", int[].class).invoke(item));
    }

    static class Scoped {
        int number;
        int argument;
        boolean enabled;
        boolean visible = true;
        static int original = 7;
        static int observed = original;
        static { original = observed > 7 ? 1 : 2; }

        Scoped() { number = 7; }
        Scoped(int n) { number = 7; argument = n; }
    }

    @Patch(Scoped.class)
    static class Limited {
        int number;
        int argument;
        Limited(int n) {
            number = match(7) + 1;
            argument = match(n) + 2;
        }
    }

    @Patch(Scoped.class)
    static class Gate {
        int argument;
        boolean enabled;
        boolean visible = match(true) && enabled;
    }

    @Patch(Scoped.class)
    static class FirstWrite {
        static int original = match(7) + 1;
    }

    @Test
    void restrictsAnExplicitConstructorAssignmentToItsOverload() throws Throwable {
        var lookup = apply(Scoped.class, Limited.class);
        var type = lookup.lookupClass();
        var get = lookup.findGetter(type, "number", int.class);
        assertEquals(7, (int) get.invoke(lookup.findConstructor(type, MethodType.methodType(void.class)).invoke()));
        var item = lookup.findConstructor(type, MethodType.methodType(void.class, int.class)).invoke(3);
        assertEquals(8, (int) get.invoke(item));
        assertEquals(5, (int) lookup.findGetter(type, "argument", int.class).invoke(item));
    }

    @Test
    void infersBooleanFromTheFieldWhenTheConstructorReturnsVoid() throws Throwable {
        var lookup = apply(Scoped.class, Gate.class);
        var type = lookup.lookupClass();
        var item = lookup.findConstructor(type, MethodType.methodType(void.class)).invoke();
        assertFalse((boolean) lookup.findGetter(type, "visible", boolean.class).invoke(item));
    }

    @Test
    void ignoresAnUnrelatedConditionalReassignmentToTheSameField() throws Throwable {
        var lookup = apply(Scoped.class, FirstWrite.class);
        var type = lookup.lookupClass();
        assertEquals(8, (int) lookup.findStaticGetter(type, "observed", int.class).invokeExact());
        assertEquals(1, (int) lookup.findStaticGetter(type, "original", int.class).invokeExact());
    }

    static class Names {
        List<String> names = new java.util.ArrayList<>();
        String label = null;
    }

    @Patch(Names.class)
    static class Immutable {
        List<String> names = java.util.Collections.unmodifiableList(match(new java.util.ArrayList<>()));
        String label = java.util.Objects.requireNonNullElse(match(null), "none");
    }

    @Test
    void checksTheDeclaredReferenceTypeAfterAnEdit() throws Throwable {
        var lookup = apply(Names.class, Immutable.class);
        var type = lookup.lookupClass();
        var item = lookup.findConstructor(type, MethodType.methodType(void.class)).invoke();
        var list = (List<?>) lookup.findGetter(type, "names", List.class).invoke(item);
        assertThrows(UnsupportedOperationException.class, list::clear);
        assertEquals("none", lookup.findGetter(type, "label", String.class).invoke(item));
    }

    public static class Chain {
        int weight = 4;
        Chain child;

        public Chain() { this(3L); }
        public Chain(long depth) {
            if (depth > 0) child = new Chain(depth - 1);
        }

        public int total() { return weight + (child == null ? 0 : child.total()); }
    }

    @Patch(Chain.class)
    static class Weight {
        int weight = match(4) + 3;
    }

    @Test
    void distinguishesDelegationFromConstructingAnotherObjectOfTheSameType() throws Exception {
        byte[] output = Weaver.apply(bytes(Chain.class), bytes(Weight.class));
        var type = new ClassLoader() {
            Class<?> load() { return defineClass(null, output, 0, output.length); }
        }.load();
        var total = type.getMethod("total");
        assertEquals(28, total.invoke(type.getConstructor().newInstance()));
        for (long n = 0; n <= 16; n++) {
            assertEquals((int) (7 * (n + 1)), total.invoke(type.getConstructor(long.class).newInstance(n)));
        }
    }

    static class Failing {
        static final int number = Integer.parseInt("bad");
    }

    @Patch(Failing.class)
    static class Recover {
        @Rule("<clinit>")
        static int read() {
            try {
                return match(Integer.parseInt("bad"));
            } catch (NumberFormatException ignored) {
                return 42;
            }
        }
    }

    @Patch(Failing.class)
    static class Propagate {
        static int number = match(Integer.parseInt("bad")) + 1;
    }

    @Test
    void defersFailureToClassInitializationAndAllowsExplicitRecovery() throws Throwable {
        var failing = apply(Failing.class, Propagate.class);
        var getter = failing.findStaticGetter(failing.lookupClass(), "number", int.class);
        var error = assertThrows(ExceptionInInitializerError.class, () -> getter.invoke());
        assertInstanceOf(NumberFormatException.class, error.getCause());
        assertThrows(NoClassDefFoundError.class, () -> getter.invoke());
        var recovered = apply(Failing.class, Recover.class);
        assertEquals(42, (int) recovered.findStaticGetter(recovered.lookupClass(), "number", int.class).invokeExact());
    }

    @Patch(Values.class)
    static class WrongName { int absent = match(3) + 1; }
    @Patch(Values.class)
    static class WrongType { long first = match(3L) + 1; }
    @Patch(Values.class)
    static class WrongKind { static int first = match(3) + 1; }
    @Patch(Values.class)
    static class WrongValue { int first = match(4) + 1; }
    @Patch(Values.class)
    static class Constant { static String CONSTANT = match("keep").trim(); }
    @Patch(Values.class)
    static class Unmarked { static { Math.abs(-1); } }
    @Patch(Values.class)
    static class BadAlias { @Rule("<clinit>") int adjust() { return match(Values.LIMIT) + 1; } }

    @Test
    void rejectsMismatchedFieldsConstantsAndInvalidStaticRules() {
        for (var rule : List.of(WrongName.class, WrongType.class, WrongKind.class, WrongValue.class,
                Constant.class, Unmarked.class, BadAlias.class)) {
            assertThrows(IllegalArgumentException.class, () -> apply(Values.class, rule), rule.getSimpleName());
        }
    }
}
