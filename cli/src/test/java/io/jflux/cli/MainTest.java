package io.jflux.cli;

import io.jflux.api.Patch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.zip.ZipFile;

import static io.jflux.api.Edit.match;
import static org.junit.jupiter.api.Assertions.*;

final class MainTest {
    public static class Target {
        public static int score(int value) {
            return Math.abs(value) - 3;
        }
    }

    @Patch(Target.class)
    static class Bonus {
        static int score(int value) {
            return match(Math.abs(value)) + 5;
        }
    }

    @Patch(Target.class)
    static class Stale {
        static int score(int value) {
            return match(Math.abs(value + 1)) + 5;
        }
    }

    @TempDir
    Path dir;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private String original;
    private String template;
    private String digest;

    @BeforeEach
    void prepare() throws IOException {
        original = fixture(Target.class);
        template = fixture(Bonus.class);
        assertEquals(0, run("hash", original));
        digest = stdout.toString(StandardCharsets.UTF_8).strip();
        assertTrue(digest.matches("[a-f0-9]{64}"));
    }

    private String fixture(Class<?> type) throws IOException {
        var path = dir.resolve(type.getSimpleName() + ".class");
        try (var in = Objects.requireNonNull(type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class"))) {
            Files.copy(in, path);
        }
        return path.toString();
    }

    private int run(String... args) {
        stdout.reset();
        stderr.reset();
        return Main.run(args, new PrintStream(stdout), new PrintStream(stderr));
    }

    @Test
    void hashesOnlyTheSuppliedBytes() throws IOException {
        var input = Files.writeString(dir.resolve("known"), "abc");
        assertEquals(0, run("hash", input.toString()));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
                + System.lineSeparator(), stdout.toString(StandardCharsets.UTF_8));
        assertEquals(0, stderr.size());
    }

    @Test
    void writesEquivalentStandaloneAndAgentClasses() throws Exception {
        var output = dir.resolve("adjusted.class");
        var archive = dir.resolve("patch file.zip");
        assertEquals(0, run("apply", original, template, output.toString(), "--expect", digest));
        assertEquals(0, run("bundle", original, template, archive.toString(), "--expect", digest));
        byte[] adjusted = Files.readAllBytes(output);
        var type = MethodHandles.lookup().defineHiddenClass(adjusted, false).lookupClass();
        assertEquals(9, type.getMethod("score", int.class).invoke(null, -7));
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(2, zip.size());
            try (var before = zip.getInputStream(zip.getEntry("original.class"));
                 var after = zip.getInputStream(zip.getEntry("patched.class"))) {
                assertArrayEquals(Files.readAllBytes(Path.of(original)), before.readAllBytes());
                assertArrayEquals(adjusted, after.readAllBytes());
            }
        }
    }

    @Test
    void rejectsChangedInputAndMissingMatchesBeforeWriting() throws IOException {
        var output = dir.resolve("out");
        assertEquals(1, run("apply", original, template, output.toString(), "--expect", "f".repeat(64)));
        assertFalse(Files.exists(output));
        assertEquals(1, run("bundle", original, fixture(Stale.class), output.toString(), "--expect", digest));
        assertFalse(Files.exists(output));
    }

    @Test
    void neverOverwritesAnExistingFile() throws IOException {
        var output = Files.writeString(dir.resolve("result"), "keep me");
        for (String command : new String[]{"apply", "bundle"}) {
            assertEquals(1, run(command, original, template, output.toString(), "--expect", digest));
            assertEquals("keep me", Files.readString(output));
        }
    }

    @Test
    void distinguishesHelpFromInvalidUsage() {
        assertEquals(0, run("--help"));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("bundle"));
        assertEquals(2, run("apply", original, template, "out"));
        assertTrue(stderr.size() > 0);
        assertEquals(2, run("bundle", original, template, "out", "--expect", "bad"));
    }
}
