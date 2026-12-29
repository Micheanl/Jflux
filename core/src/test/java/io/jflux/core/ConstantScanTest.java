package io.jflux.core;

import io.jflux.api.Inlined;
import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ConstantScanTest {
    public static class Config {
        public static final int SIZE = 73;
        public static final String UNIT = "km";
        public static int self() { return SIZE; }
    }

    @Patch(Config.class)
    static class Rules {
        static final int SIZE = 300;
        static final String UNIT = "mi";
    }

    public static class Reader {
        public static final int COPY = Config.SIZE;
        public static int choose(boolean use) { return use ? Config.SIZE : 73; }
        public static int choose(int n) { return n; }
        public static String unit() { return Config.UNIT; }
    }

    static class Unrelated {
        static int literal() { return 73; }
    }

    private static Map<String, byte[]> classes() throws Exception {
        return Map.of(Config.class.getName(), bytes(Config.class), Reader.class.getName(), bytes(Reader.class),
                Unrelated.class.getName(), bytes(Unrelated.class));
    }

    private static Class<?> load(Map<String, byte[]> output, Class<?> source) {
        var bytes = output.get(source.getName());
        return new ClassLoader() {
            Class<?> load() { return defineClass(null, bytes, 0, bytes.length); }
        }.load();
    }

    @Test
    void identifiesDirectUsesAndAppliesOnlyReviewedOccurrences() throws Exception {
        var input = classes();
        var template = bytes(Rules.class);
        var found = Constants.scan(input, template);
        String reader = Reader.class.getName() + "#";
        assertEquals(List.of("choose(Z)I@1", "choose(Z)I@2"), found.stream()
                .map(Constants.Candidate::site).filter(s -> s.startsWith(reader + "choose"))
                .map(s -> s.substring(reader.length())).toList());
        assertTrue(found.stream().anyMatch(c -> c.site().equals(reader + "COPY:I")));
        assertTrue(found.stream().anyMatch(c -> c.site().equals(reader + "unit()Ljava/lang/String;@1")
                && c.evidence().equals("owner-reference")));
        assertTrue(found.stream().anyMatch(c -> c.site().startsWith(Unrelated.class.getName() + "#")
                && c.evidence().equals("value-only")));
        var reviewed = found.stream().filter(c -> !c.site().endsWith("@2")
                && !c.site().startsWith(Unrelated.class.getName() + "#")).toList();
        var output = Constants.apply(input, template, reviewed);
        var owner = load(output, Config.class);
        var caller = load(output, Reader.class);
        assertEquals(300, owner.getField("SIZE").get(null));
        assertEquals(300, owner.getMethod("self").invoke(null));
        assertEquals(300, caller.getField("COPY").get(null));
        var choose = caller.getMethod("choose", boolean.class);
        assertEquals(300, choose.invoke(null, true));
        assertEquals(73, choose.invoke(null, false));
        assertEquals("mi", caller.getMethod("unit").invoke(null));
        assertArrayEquals(input.get(Unrelated.class.getName()), output.get(Unrelated.class.getName()));
        assertArrayEquals(bytes(Reader.class), input.get(Reader.class.getName()));
        assertThrows(IllegalArgumentException.class, () -> Constants.apply(input, template, List.of()));
    }

    static class Mixed {
        static int other() { return Config.self() + 73; }
    }

    static class Qualified {
        static int value(Config obj) { return 73; }
    }

    @Test
    void separatesClassHintsFromMemberReferencesAndParameterTypes() throws Exception {
        var input = new java.util.HashMap<>(classes());
        input.put(Mixed.class.getName(), bytes(Mixed.class));
        input.put(Qualified.class.getName(), bytes(Qualified.class));
        var results = Constants.scan(input, bytes(Rules.class));
        assertTrue(results.stream().anyMatch(c -> c.site().contains("#other") && c.evidence().equals("owner-member")));
        assertTrue(results.stream().anyMatch(c -> c.site().contains("#value") && c.evidence().equals("signature")));
    }

    static class Indirect {
        static int viaCopy() { return Reader.COPY; }
    }

    @Test
    void flagsPossibleReadersOfAConstantCopy() throws Exception {
        var all = new java.util.HashMap<>(classes());
        all.put(Indirect.class.getName(), bytes(Indirect.class));
        var hits = Constants.scan(all, bytes(Rules.class));
        assertTrue(hits.stream().anyMatch(c -> c.site().contains("#viaCopy") && c.evidence().equals("alias-reference")),
                hits::toString);
    }

    public static class Flow {
        public static int bump(int n) { n += Config.SIZE; return n; }
        public static int sparse(int n) {
            return switch (n) { case Config.SIZE -> 1; case 9999 -> 2; default -> 0; };
        }
        public static int dense(int n) {
            return switch (n) {
                case 71 -> 1;
                case 72 -> 2;
                case Config.SIZE -> 3;
                case 74 -> 4;
                default -> 0;
            };
        }
        public static int independent(String text, int key) {
            int code = text.hashCode();
            return switch (key) { case 563 -> Config.SIZE; default -> code; };
        }
        public static int strings(String unit) {
            return switch (unit) { case Config.UNIT -> 20; default -> 10; };
        }
    }

    @Patch(Config.class) static class Move { static final int SIZE = 65537; }
    @Patch(Config.class) static class Collision { static final int SIZE = 74; }

    @Test
    void discoversEncodedIncrementsAndSwitchKeysWithoutTouchingOtherBranches() throws Exception {
        var input = Map.of(Flow.class.getName(), bytes(Flow.class), Config.class.getName(), bytes(Config.class));
        var patch = bytes(Move.class);
        var found = Constants.scan(input, patch);
        assertTrue(found.stream().anyMatch(c -> c.site().endsWith("bump(I)I@inc1")));
        assertTrue(found.stream().anyMatch(c -> c.site().endsWith("dense(I)I@case1")));
        assertTrue(found.stream().anyMatch(c -> c.site().endsWith("sparse(I)I@case1")));
        var result = Constants.apply(input, patch, found);
        var type = load(result, Flow.class);
        for (int n : new int[]{Integer.MIN_VALUE, -1, 0, 71, 72, 73, 74, 9999, 65537, Integer.MAX_VALUE}) {
            assertEquals(n + 65537, type.getMethod("bump", int.class).invoke(null, n));
            assertEquals(n == 65537 ? 1 : n == 9999 ? 2 : 0, type.getMethod("sparse", int.class).invoke(null, n));
            int dense = switch (n) { case 71 -> 1; case 72 -> 2; case 65537 -> 3; case 74 -> 4; default -> 0; };
            assertEquals(dense, type.getMethod("dense", int.class).invoke(null, n));
        }
        assertThrows(IllegalArgumentException.class, () -> Constants.apply(input, bytes(Collision.class), found));
    }

    @Test
    void keepsOrdinaryCallsNextToAnUnrelatedIntegerSwitchEditable() throws Exception {
        var input = Map.of(Flow.class.getName(), bytes(Flow.class), Config.class.getName(), bytes(Config.class));
        var patch = bytes(Move.class);
        var selected = Constants.scan(input, patch).stream().filter(c -> c.site().contains("#independent")).toList();
        var type = load(Constants.apply(input, patch, selected), Flow.class);
        var method = type.getMethod("independent", String.class, int.class);
        assertEquals(65537, method.invoke(null, "x", 563));
        assertEquals("x".hashCode(), method.invoke(null, "x", 1));
    }

    @Test
    void neverApprovesAStringSwitchLiteralWithoutItsDispatchKey() throws Exception {
        var input = Map.of(Flow.class.getName(), bytes(Flow.class), Config.class.getName(), bytes(Config.class));
        var hits = Constants.scan(input, bytes(Rules.class));
        assertTrue(hits.stream().anyMatch(c -> c.site().contains("#strings") && c.evidence().equals("string-switch")));
        assertThrows(IllegalArgumentException.class, () -> Constants.apply(input, bytes(Rules.class), hits));
    }

    public static class Narrow {
        public static final int count = Config.SIZE;
        public static int count() { return count; }
        public static byte value = Config.SIZE;
        public static byte limit() { return Config.SIZE; }
        public static byte conditional(boolean use) { return use ? Config.SIZE : (byte) 3; }
    }

    @Patch(Config.class) static class Wider { static final int SIZE = 300; }

    @Test
    void rejectsDirectNarrowingAndDisambiguatesFieldsFromMethods() throws Exception {
        var input = Map.of(Narrow.class.getName(), bytes(Narrow.class), Config.class.getName(), bytes(Config.class));
        var patch = bytes(Wider.class);
        var hits = Constants.scan(input, patch);
        for (String token : List.of("#limit(", "#conditional(", "#<clinit>")) {
            var selected = hits.stream().filter(c -> c.site().contains(token)).toList();
            assertEquals(1, selected.size());
            assertThrows(IllegalArgumentException.class, () -> Constants.apply(input, patch, selected), token);
        }
        var copies = hits.stream().filter(c -> c.site().contains("#count")).toList();
        assertEquals(2, copies.size());
        var result = load(Constants.apply(input, patch, copies), Narrow.class);
        assertEquals(300, result.getField("count").get(null));
        assertEquals(300, result.getMethod("count").invoke(null));
    }

    public static class Label {
        public final String value;
        public Label(String value) { this.value = value; }
    }

    @Patch(Label.class)
    static class Trim {
        static final String END = "!";

        Trim(String value) {
            io.jflux.api.Edit.match(value).concat(END);
        }
    }

    @Patch(Label.class)
    static class MixedRules {
        @Inlined("#ignored") static final String END = "!";

        MixedRules(String value) {
            io.jflux.api.Edit.match(value).concat(END);
        }
    }

    @Test
    void appliesConstructorTemplatesWithPrivateConstantsAndRejectsMixedEdits() throws Exception {
        var input = Map.of(Label.class.getName(), bytes(Label.class));
        var output = Weaver.applyAll(input, bytes(Trim.class));
        var label = load(output, Label.class);
        var object = label.getConstructor(String.class).newInstance("label");
        assertEquals("label!", label.getField("value").get(object));
        assertThrows(IllegalArgumentException.class, () -> Weaver.applyAll(input, bytes(MixedRules.class)));
    }
}
