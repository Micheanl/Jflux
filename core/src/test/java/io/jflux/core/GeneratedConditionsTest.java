package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GeneratedConditionsTest {
    private static final int CASES = 128;
    private static final String HEADER = """
            package io.jflux.core;
            class Gates {
                static int trace;
                static boolean read(int bits, int index) {
                    trace = trace * 10 + index + 1;
                    return (bits & (1 << index)) != 0;
                }
            """;

    @Test
    void matchesJavacResultsAndEvaluationOrder(@TempDir Path dir) throws Throwable {
        compare(dir, false);
    }

    @Test
    void matchesJavacForNestedConditionalValuesAndTheirSideEffects(@TempDir Path dir) throws Throwable {
        compare(dir, true);
    }

    private static void compare(Path dir, boolean select) throws Throwable {
        var random = new Random(25);
        var original = new StringBuilder(HEADER);
        var manual = new StringBuilder(HEADER);
        var rules = new StringBuilder("""
                package io.jflux.core;
                import static io.jflux.api.Edit.when;
                import static io.jflux.api.Edit.match;
                @io.jflux.api.Patch(Gates.class)
                class Rules {
                """);
        for (int i = 0; i < CASES; i++) {
            String before = condition(random, 2 + random.nextInt(4));
            String after = condition(random, 2 + random.nextInt(4));
            if (select) {
                String choice = "(%s ? 2 : (%s ? -3 : 4))".formatted(before, after);
                String method = "static int gate%d(int bits){trace=0; int v=%s; return 10*trace+v;}\n";
                original.append(method.formatted(i, choice));
                manual.append(method.formatted(i, choice + " + 1"));
                rules.append("static int gate%d(int bits){return match(%s)+1;}\n".formatted(i, choice));
                continue;
            }
            String method = "static int gate%d(int bits){trace=0; if(%s) return trace; return -trace;}\n";
            original.append(method.formatted(i, before));
            manual.append(method.formatted(i, after));
            rules.append("static void gate%d(int bits){when(%s,%s);}\n".formatted(i, before, after));
        }
        Path base = compile(dir.resolve("base"), original.append('}'), rules.append('}'));
        Path reference = compile(dir.resolve("reference"), manual.append('}'), "");
        byte[] patched = Weaver.apply(Files.readAllBytes(base.resolve("Gates.class")),
                Files.readAllBytes(base.resolve("Rules.class")));
        var actual = MethodHandles.lookup().defineHiddenClass(patched, true);
        var expected = MethodHandles.lookup().defineHiddenClass(Files.readAllBytes(reference.resolve("Gates.class")), true);
        var type = MethodType.methodType(int.class, int.class);
        for (int i = 0; i < CASES; i++) {
            var direct = expected.findStatic(expected.lookupClass(), "gate" + i, type);
            var edited = actual.findStatic(actual.lookupClass(), "gate" + i, type);
            for (int bits = 0; bits < 32; bits++) {
                assertEquals((int) direct.invokeExact(bits), (int) edited.invokeExact(bits), "gate" + i + "/" + bits);
            }
        }
    }

    private static String condition(Random random, int leaves) {
        String not = random.nextInt(4) == 0 ? "!" : "";
        if (leaves == 1) return not + "Gates.read(bits," + random.nextInt(5) + ")";
        int left = 1 + random.nextInt(leaves - 1);
        return not + "(" + condition(random, left) + (random.nextBoolean() ? "&&" : "||")
                + condition(random, leaves - left) + ")";
    }

    private static Path compile(Path dir, CharSequence target, CharSequence rules) throws Exception {
        Files.createDirectories(dir);
        var source = Files.writeString(dir.resolve("Gates.java"), target);
        var patch = Files.writeString(dir.resolve("Rules.java"), rules);
        var api = Path.of(Patch.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-g:none",
                "-classpath", api.toString(), "-d", dir.toString(), source.toString(), patch.toString());
        assertEquals(0, status);
        return dir.resolve("io/jflux/core");
    }
}
