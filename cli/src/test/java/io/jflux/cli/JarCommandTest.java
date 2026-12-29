package io.jflux.cli;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static io.jflux.api.Edit.match;
import static org.junit.jupiter.api.Assertions.*;

class JarCommandTest {
    public static class Vendor {
        public static int price(int x) { return Math.abs(x) + 1; }
        public static final int MAX = 73;
    }

    public static class Reader {
        public static int read(boolean enabled) { return enabled ? Vendor.MAX : 73; }
    }

    @Patch(Vendor.class)
    static class Price {
        static int price(int x) { return match(Math.abs(x)) * 2; }
    }

    @Patch(Vendor.class)
    static class Increase {
        static final int MAX = 91;
    }

    @TempDir Path dir;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    private int run(String... args) {
        stdout.reset();
        stderr.reset();
        return Main.run(args, new PrintStream(stdout), new PrintStream(stderr));
    }

    private String text() { return stdout.toString(StandardCharsets.UTF_8); }

    private byte[] bytes(Class<?> type) throws IOException {
        try (var source = type.getResourceAsStream("/" + resource(type))) {
            return source.readAllBytes();
        }
    }

    private static String resource(Class<?> type) { return type.getName().replace('.', '/') + ".class"; }

    private Path archive() throws IOException {
        var path = dir.resolve("test vendor.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(path))) {
            for (var type : new Class<?>[]{Vendor.class, Reader.class}) {
                out.putNextEntry(new JarEntry(resource(type)));
                out.write(bytes(type));
                out.closeEntry();
            }
        }
        return path;
    }

    private Class<?> load(Path path, Class<?> original) throws IOException {
        try (var jar = new JarFile(path.toFile())) {
            var code = jar.getInputStream(jar.getJarEntry(resource(original))).readAllBytes();
            return new ClassLoader() {
                Class<?> load() { return defineClass(null, code, 0, code.length); }
            }.load();
        }
    }

    @Test
    void rewritesOnlyTheTargetOfAnOrdinaryTemplate() throws Exception {
        var jar = archive();
        var input = Files.readAllBytes(jar);
        var rule = Files.write(dir.resolve("Price.class"), bytes(Price.class));
        var patched = dir.resolve("out.jar");
        assertEquals(0, run("hash", jar.toString()));
        var digest = text().strip();
        assertEquals(0, run("apply", jar.toString(), rule.toString(), patched.toString(), "--expect", digest), stderr::toString);
        assertEquals(9, load(patched, Vendor.class).getMethod("price", int.class).invoke(null, -4));
        try (var out = new JarFile(patched.toFile())) {
            assertArrayEquals(bytes(Reader.class), out.getInputStream(out.getJarEntry(resource(Reader.class))).readAllBytes());
        }
        assertArrayEquals(input, Files.readAllBytes(jar));
        assertEquals(1, run("apply", jar.toString(), rule.toString(), jar.toString(), "--expect", digest));
        assertArrayEquals(input, Files.readAllBytes(jar));
        var bad = dir.resolve("stale.jar");
        assertEquals(1, run("apply", jar.toString(), rule.toString(), bad.toString(), "--expect", "0".repeat(64)));
        assertFalse(Files.exists(bad));
    }

    @Test
    void scanPinsTheJarAndTemplateAndNeverApprovesAnAmbiguousLoad() throws Exception {
        var jar = archive();
        var rule = Files.write(dir.resolve("Increase.class"), bytes(Increase.class));
        var out = dir.resolve("out.jar");
        var plan = dir.resolve("review.txt");
        assertEquals(0, run("scan", jar.toString(), rule.toString()), stderr::toString);
        String report = text();
        String prefix = "MAX " + Reader.class.getName() + "#read(Z)I@";
        assertTrue(report.contains("? " + prefix + "1 "), report);
        assertTrue(report.contains("? " + prefix + "2 "), report);
        String[] args = {"apply", jar.toString(), rule.toString(), out.toString(), "--uses", plan.toString()};
        Files.writeString(plan, report);
        assertEquals(1, run(args));
        assertFalse(Files.exists(out));
        var selected = report.replace("? " + prefix + "1 ", "+ " + prefix + "1 ");
        Files.writeString(plan, selected);
        assertEquals(0, run(args), stderr::toString);
        var read = load(out, Reader.class).getMethod("read", boolean.class);
        assertEquals(91, read.invoke(null, true));
        assertEquals(73, read.invoke(null, false));
        assertEquals(91, load(out, Vendor.class).getField("MAX").get(null));
        Files.delete(out);
        Files.writeString(plan, selected.replace("@1 ", "@8 "));
        assertEquals(1, run(args));
        assertFalse(Files.exists(out));
        Files.writeString(plan, selected);
        Files.write(rule, bytes(Price.class));
        assertEquals(1, run(args));
        assertTrue(stderr.toString().contains("template"), stderr::toString);
        Files.write(rule, bytes(Increase.class));
        Files.write(jar, new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
        assertEquals(1, run(args));
        assertTrue(stderr.toString().contains("input"), stderr::toString);
        assertFalse(Files.exists(out));
    }
}
