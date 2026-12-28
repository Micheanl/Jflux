package io.jflux.core;

import io.jflux.api.Inlined;
import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.util.List;
import java.util.Map;

import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ConstantsTest {
    public static class Flags {
        public static final int LIMIT = 7;
        public static final int SAME = 7;
        public static final long MASK = 1L;
        public static final String NAME = "first";
        public static final boolean ENABLED = true;
        public static final double ZERO = 0.0;
        public static final float FACTOR = 0.5f;
        public static final char LETTER = 'a';
        public static final byte TINY = 3;
        public static final short SHORT = 300;
        public static final int RUNTIME = Math.abs(-7);
        public static int read() { return LIMIT; }
    }

    public static class Caller {
        public static final String ALIAS = Flags.NAME;
        public static int choose(boolean flag) { return flag ? 7 : Flags.LIMIT; }
        public static int read() { return Flags.LIMIT; }
        public static int read(int n) { return n + 7; }
        public static int duplicate() { return Flags.SAME; }
        public static String name() { return Flags.NAME; }
        public static String literal() { return "first"; }
        public static boolean enabled() { return Flags.ENABLED; }
        public static long mask() { return Flags.MASK; }
        public static double zero() { return Flags.ZERO; }
        public static float factor() { return Flags.FACTOR; }
        public static char letter() { return Flags.LETTER; }
        public static byte tiny() { return Flags.TINY; }
        public static short number() { return Flags.SHORT; }
    }

    private static final String CALL = "io.jflux.core.ConstantsTest$Caller#";

    @Patch(Flags.class)
    static class Edit {
        @Inlined({"#read", CALL + "choose@2", CALL + "read()I"})
        static final int LIMIT = 100_000;
        @Inlined(CALL + "mask") static final long MASK = Long.MIN_VALUE;
        @Inlined({CALL + "ALIAS", CALL + "name"}) static final String NAME = "second";
        @Inlined(CALL + "enabled") static final boolean ENABLED = false;
        @Inlined(CALL + "zero") static final double ZERO = -0.0;
        @Inlined(CALL + "factor") static final float FACTOR = -2.5f;
        @Inlined(CALL + "letter") static final char LETTER = '中';
        @Inlined(CALL + "tiny") static final byte TINY = -128;
        @Inlined(CALL + "number") static final short SHORT = -300;
    }

    private static Map<String, byte[]> input() throws Exception {
        return Map.of(Flags.class.getName(), bytes(Flags.class), Caller.class.getName(), bytes(Caller.class));
    }

    private static Class<?> load(Map<String, byte[]> result, Class<?> original) {
        var code = result.get(original.getName());
        return new ClassLoader() {
            Class<?> load() { return defineClass(null, code, 0, code.length); }
        }.load();
    }

    @Test
    void patchesExactSitesWithoutTouchingEquivalentLiteralsOrOtherOverloads() throws Exception {
        var source = input();
        var output = Constants.apply(source, bytes(Edit.class));
        var owner = load(output, Flags.class);
        var caller = load(output, Caller.class);
        assertEquals(100_000, owner.getMethod("read").invoke(null));
        assertEquals(100_000, caller.getMethod("read").invoke(null));
        for (int n = -32; n <= 32; n++) {
            assertEquals(n + 7, caller.getMethod("read", int.class).invoke(null, n));
            assertEquals(n < 0 ? 7 : 100_000, caller.getMethod("choose", boolean.class).invoke(null, n < 0));
        }
        assertEquals(7, owner.getField("SAME").get(null));
        assertEquals(7, caller.getMethod("duplicate").invoke(null));
        assertEquals("first", caller.getMethod("literal").invoke(null));
        assertEquals("second", caller.getField("ALIAS").get(null));
        var fields = Map.of("LIMIT", "read", "MASK", "mask", "NAME", "name", "ENABLED", "enabled",
                "ZERO", "zero", "FACTOR", "factor", "LETTER", "letter", "TINY", "tiny", "SHORT", "number");
        for (var entry : fields.entrySet()) {
            Object expected = Edit.class.getDeclaredField(entry.getKey()).get(null);
            assertEquals(expected, owner.getField(entry.getKey()).get(null));
            assertEquals(expected, caller.getMethod(entry.getValue()).invoke(null));
        }
        for (var entry : input().entrySet()) {
            var file = ClassFile.of();
            assertArrayEquals(entry.getValue(), source.get(entry.getKey()));
            assertEquals(file.parse(entry.getValue()).majorVersion(), file.parse(output.get(entry.getKey())).majorVersion());
        }
    }

    @Test
    void singleClassModePointsConstantRulesToTheBatchApi() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> Weaver.apply(bytes(Flags.class), bytes(Edit.class)));
        assertTrue(error.getMessage().contains("class directory"), error::getMessage);
    }

    @Patch(Flags.class) static class Missing { @Inlined(CALL + "missing") static final int LIMIT = 10; }
    @Patch(Flags.class) static class Unmarked { static final int LIMIT = 10; }
    @Patch(Flags.class) static class Ambiguous { @Inlined(CALL + "choose") static final int LIMIT = 10; }
    @Patch(Flags.class) static class Overload { @Inlined(CALL + "read") static final int LIMIT = 10; }
    @Patch(Flags.class) static class Outside { @Inlined(CALL + "choose@3") static final int LIMIT = 10; }
    @Patch(Flags.class) static class WrongType { @Inlined("#read") static final long LIMIT = 10L; }
    @Patch(Flags.class) static class WrongValue { @Inlined(CALL + "name") static final int LIMIT = 10; }
    @Patch(Flags.class) static class Computed { @Inlined("#read") static final int RUNTIME = 10; }
    @Patch(Flags.class) static class Mixed {
        @Inlined("#read") static final int LIMIT = 10;
        static int change(int n) { return n; }
    }
    @Patch(Flags.class) static class Conflict {
        @Inlined("#read") static final int LIMIT = 1;
        @Inlined("#read") static final int SAME = 2;
    }

    @Test
    void rejectsUnknownOrAmbiguousTargetsBeforePublishingAnyChanges() throws Exception {
        var original = input();
        for (var rule : List.of(Missing.class, Unmarked.class, Ambiguous.class, Overload.class, Outside.class,
                WrongType.class, WrongValue.class, Computed.class, Mixed.class, Conflict.class)) {
            assertThrows(IllegalArgumentException.class, () -> Constants.apply(original, bytes(rule)), rule.getSimpleName());
        }
        assertThrows(IllegalArgumentException.class, () -> Constants.apply(
                Map.of(Flags.class.getName(), bytes(Flags.class)), bytes(Edit.class)));
        input().forEach((key, value) -> assertArrayEquals(value, original.get(key)));
    }
}
