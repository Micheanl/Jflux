package io.jflux.cli;

import io.jflux.api.Inlined;
import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class BatchTest {
    static class Limits { static final int MAX = 7; }
    static class Caller { static int get() { return Limits.MAX; } }
    @Patch(Limits.class)
    static class Update {
        @Inlined("io.jflux.cli.BatchTest$Caller#get")
        static final int MAX = 12;
    }

    @TempDir Path dir;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    private int run(String... args) {
        stdout.reset();
        stderr.reset();
        return Main.run(args, new PrintStream(stdout), new PrintStream(stderr));
    }

    private Path copy(Path root, Class<?> type) throws Exception {
        String name = type.getName().replace('.', '/') + ".class";
        var file = root.resolve(name);
        Files.createDirectories(file.getParent());
        try (var in = type.getResourceAsStream("/" + name)) {
            Files.copy(in, file);
        }
        return file;
    }

    @Test
    void pinsTheWholeInputAndPublishesTheSameChangesForBothModes() throws Exception {
        var root = dir.resolve("classes");
        var before = copy(root, Caller.class);
        assertEquals(0, run("hash", root.toString()));
        String stale = stdout.toString().strip();
        copy(root, Limits.class);
        assertEquals(0, run("hash", root.toString()));
        String hash = stdout.toString().strip();
        assertNotEquals(stale, hash);
        var rule = copy(dir.resolve("rules"), Update.class).toString();
        var out = dir.resolve("offline");
        String input = root.toString();
        assertEquals(1, run("apply", input, rule, out.toString(), "--expect", stale));
        assertFalse(Files.exists(out));
        assertEquals(0, run("apply", input, rule, out.toString(), "--expect", hash), stderr.toString());
        String relative = root.relativize(before).toString().replace('\\', '/');
        byte[] patched = Files.readAllBytes(out.resolve(relative));
        assertEquals(1, run("apply", input, rule, out.toString(), "--expect", hash));
        assertArrayEquals(patched, Files.readAllBytes(out.resolve(relative)));
        var archive = dir.resolve("both.zip");
        assertEquals(0, run("bundle", input, rule, archive.toString(), "--expect", hash));
        try (var zip = new ZipFile(archive.toFile())) {
            assertEquals(4, zip.size());
            assertArrayEquals(Files.readAllBytes(before), zip.getInputStream(zip.getEntry("original/" + relative)).readAllBytes());
            assertArrayEquals(patched, zip.getInputStream(zip.getEntry("patched/" + relative)).readAllBytes());
        }
        Files.write(before, patched);
        assertEquals(1, run("bundle", input, rule, dir.resolve("stale.zip").toString(), "--expect", hash));
        assertFalse(Files.exists(dir.resolve("stale.zip")));
    }

    @Test
    void rejectsAClassStoredUnderTheWrongName() throws Exception {
        var root = dir.resolve("classes");
        var file = copy(root, Limits.class);
        Files.move(file, root.resolve("Other.class"));
        assertEquals(1, run("hash", root.toString()));
    }
}
