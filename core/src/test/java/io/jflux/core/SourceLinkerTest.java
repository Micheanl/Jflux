package io.jflux.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SourceLinkerTest {
    @TempDir Path directory;

    private Map<String, byte[]> compile(Path source, String... options) throws IOException {
        var output = Files.createTempDirectory(directory, "compiled");
        var args = new ArrayList<>(List.of(options));
        args.addAll(List.of("-proc:none", "-Xlint:-options", "-d", output.toString(), source.toString()));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        var result = new HashMap<String, byte[]>();
        try (var paths = Files.list(output.resolve("vendor"))) {
            for (var file : paths.toList()) {
                result.put("vendor." + file.getFileName().toString().replace(".class", ""), Files.readAllBytes(file));
            }
        }
        return result;
    }

    @Test
    void identicalClassBytesCanRequireDifferentCallerEdits() throws IOException {
        String code = """
                package vendor;
                class Limits { static final int MAX = 7; }
                class Caller {
                    int first() { return %s; }
                    int second() { return %s; }
                }
                """;
        var file = directory.resolve("Caller.java");
        var first = compile(Files.writeString(file, code.formatted("Limits.MAX", "7")), "-g:none");
        var a = SourceLinker.rebuild(first, directory, "vendor.Limits", Map.of("MAX", 12));
        var second = compile(Files.writeString(file, code.formatted("7", "Limits.MAX")), "-g:none");
        var b = SourceLinker.rebuild(second, directory, "vendor.Limits", Map.of("MAX", 12));
        assertArrayEquals(first.get("vendor.Caller"), second.get("vendor.Caller"));
        assertFalse(java.util.Arrays.equals(a.get("vendor.Caller"), b.get("vendor.Caller")));
    }

    @Test
    void relinksFoldedUsesWithoutTouchingUnrelatedEqualValues() throws IOException {
        String template = """
                package vendor;
                class Config { static final int LIMIT = %s, OTHER = 5; }
                class Derived { static final int TOTAL = Config.LIMIT * 3; }
                @interface Count { int value(); }
                @Count(Config.LIMIT)
                class App {
                    String banner() { return "size=" + Derived.TOTAL; }
                    int run(int n) {
                        switch (n) {
                            case Config.LIMIT: return 5;
                            default: return Config.OTHER;
                        }
                    }
                }
                class Untouched { int literal() { return 5; } }
                """;
        var source = directory.resolve("App.java");
        var expected = compile(Files.writeString(source, template.formatted("11")));
        var original = compile(Files.writeString(source, template.formatted("2 + 3")));
        var linked = SourceLinker.rebuild(original, directory, "vendor.Config", Map.of("LIMIT", 11));
        assertEquals(expected.keySet(), linked.keySet());
        expected.forEach((name, bytes) -> assertArrayEquals(bytes, linked.get(name), name));
        assertEquals(template.formatted("2 + 3"), Files.readString(source));
    }

    @Test
    void reproducesNestedOwnersAndDebugProfilesAcrossTargetReleases() throws IOException {
        String template = """
                package vendor;
                class Flags { interface Data { int VALUE = %s; } }
                class Caller {
                    int total(int n) {
                        int base = Flags.Data.VALUE + 1;
                        return n + base;
                    }
                }
                """;
        var source = directory.resolve("Flags.java");
        for (String release : List.of("8", "17", "21", "25")) {
            for (String debug : List.of("-g:none", "-g")) {
                var expected = compile(Files.writeString(source, template.formatted("29")), "--release", release, debug);
                var original = compile(Files.writeString(source, template.formatted("7")), "--release", release, debug);
                var linked = SourceLinker.rebuild(original, directory, "vendor.Flags$Data", Map.of("VALUE", 29));
                expected.forEach((name, bytes) -> assertArrayEquals(bytes, linked.get(name), name + release + debug));
            }
        }
    }

    @Test
    void emitsEveryConstantTypeIncludingEscapesAndFloatingPointBoundaries() throws Exception {
        var source = Files.writeString(directory.resolve("Values.java"), """
                package vendor;
                public interface Values {
                    boolean enabled = false;
                    byte minimum = 1;
                    short maximum = 1;
                    char letter = 'a';
                    int count = 0;
                    long size = 0;
                    float weight = 1;
                    double ratio = 1;
                    String name = "before";
                }
                """);
        Map<String, Object> values = Map.of("enabled", true, "minimum", Byte.MIN_VALUE,
                "maximum", Short.MAX_VALUE, "letter", '\'', "count", Integer.MIN_VALUE, "size", Long.MIN_VALUE,
                "weight", -0.0f, "ratio", Double.POSITIVE_INFINITY, "name", "\"\\n\n\r\t\\u000d\000\u2603");
        var linked = SourceLinker.rebuild(compile(source), directory, "vendor.Values", values);
        var bytes = linked.get("vendor.Values");
        var type = new ClassLoader() {
            Class<?> load() { return defineClass(null, bytes, 0, bytes.length); }
        }.load();
        for (var entry : values.entrySet()) {
            assertEquals(entry.getValue(), type.getField(entry.getKey()).get(null));
        }
    }

    @Test
    void rejectsStaleSourcesMissingCallersAndInvalidSwitchCases() throws IOException {
        String code = """
                package vendor;
                class Config { static final int LIMIT = 7; }
                class Caller {
                    int run(int n) {
                        switch (n) {
                            case Config.LIMIT: return 1;
                            case 9: return 2;
                            default: return 0;
                        }
                    }
                }
                """;
        var file = Files.writeString(directory.resolve("Config.java"), code);
        var original = compile(file);
        assertThrows(IllegalArgumentException.class, () ->
                SourceLinker.rebuild(original, directory, "vendor.Config", Map.of("LIMIT", 9)));
        Files.writeString(file, code.replace("return 2", "return 3"));
        assertThrows(IllegalArgumentException.class, () ->
                SourceLinker.rebuild(original, directory, "vendor.Config", Map.of("LIMIT", 8)));
        Files.writeString(file, code.substring(0, code.indexOf("class Caller")));
        assertThrows(IllegalArgumentException.class, () ->
                SourceLinker.rebuild(original, directory, "vendor.Config", Map.of("LIMIT", 8)));
        assertFalse(Files.exists(directory.resolve("vendor")));
    }

    @Test
    void preservesParameterMetadataAndLegalDollarIdentifiers() throws IOException {
        String template = """
                package vendor;
                class Price$Cents { static final int VALUE = %s; }
                record Order(int quantity) {
                    int total(int tax) { return Price$Cents.VALUE * quantity + tax; }
                }
                """;
        var source = directory.resolve("Order.java");
        for (String[] options : List.of(new String[]{"-g"}, new String[]{"-g", "-parameters"})) {
            var expected = compile(Files.writeString(source, template.formatted("3")), options);
            var original = compile(Files.writeString(source, template.formatted("1")), options);
            var linked = SourceLinker.rebuild(original, directory, "vendor.Price$Cents", Map.of("VALUE", 3));
            expected.forEach((name, bytes) -> assertArrayEquals(bytes, linked.get(name), name));
        }
    }

    @Test
    void roundTripsSpecialFloatingValuesWithoutChangingTheSignOfZero() throws Exception {
        var source = Files.writeString(directory.resolve("Values.java"), """
                package vendor;
                public interface Values {
                    float single = 1;
                    double wide = 1;
                }
                """);
        var original = compile(source);
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                -0.0, Double.MIN_VALUE, Double.MAX_VALUE, Float.MIN_VALUE, Float.MAX_VALUE}) {
            var linked = SourceLinker.rebuild(original, directory, "vendor.Values",
                    Map.of("single", (float) value, "wide", value));
            byte[] bytes = linked.get("vendor.Values");
            var type = new ClassLoader() {
                Class<?> load() { return defineClass(null, bytes, 0, bytes.length); }
            }.load();
            assertEquals((float) value, type.getField("single").get(null));
            assertEquals(value, type.getField("wide").get(null));
        }
    }

    @Test
    void keepsLaterDebugLineNumbersForMultilineInitializers() throws IOException {
        String template = """
                package vendor;
                class Flags {
                    static final int ID = %s;
                    int unrelated() { return 42; }
                }
                """;
        var source = directory.resolve("Flags.java");
        var expected = compile(Files.writeString(source, template.formatted("-2\n")), "-g");
        var original = compile(Files.writeString(source, template.formatted("1 +\n    2")), "-g");
        var linked = SourceLinker.rebuild(original, directory, "vendor.Flags", Map.of("ID", -2));
        assertArrayEquals(expected.get("vendor.Flags"), linked.get("vendor.Flags"));
    }
}
