package io.jflux.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.lang.constant.ConstantDescs.CD_int;
import static org.junit.jupiter.api.Assertions.*;

class JarArchiveTest {
    @TempDir Path directory;

    private static final String TARGET = "lib/Target.class";
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String SERVICE = "META-INF/services/lib.Service";
    private static final byte[] HEADER = text("Manifest-Version: 1.0\r\nMain-Class: lib.Target\r\n\r\n");
    private static final byte[] ORIGINAL = code("lib.Target", 7);
    private static final byte[] PATCHED = code("lib.Target", 30000);

    private static byte[] text(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] code(String name, int result) {
        return ClassFile.of().build(ClassDesc.of(name), b -> {
            b.withFlags(ClassFile.ACC_PUBLIC);
            b.withMethodBody("read", MethodTypeDesc.of(CD_int), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> code.loadConstant(result).ireturn());
        });
    }

    private record Item(String name, byte[] data) {}

    private static byte[] archive(Item... items) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(buffer)) {
            zip.setComment("JFlux 名称");
            for (int i = 0; i < items.length; i++) {
                var item = items[i];
                var entry = new ZipEntry(item.name);
                entry.setTime(1718035200000L);
                entry.setComment("entry-" + i);
                entry.setExtra(new byte[]{4, 7, 1, 0, 3});
                if (i % 2 == 1) {
                    var crc = new CRC32();
                    crc.update(item.data);
                    entry.setMethod(ZipEntry.STORED);
                    entry.setCrc(crc.getValue());
                    entry.setSize(item.data.length);
                }
                zip.putNextEntry(entry);
                zip.write(item.data);
                zip.closeEntry();
            }
        }
        return buffer.toByteArray();
    }

    @Test
    void changesOnlySelectedClassesAndPreservesArchiveMetadata() throws Exception {
        var other = code("lib.Other", 7);
        var items = new Item[]{new Item(MANIFEST, HEADER), new Item(TARGET, ORIGINAL),
                new Item("lib/Other.class", other), new Item("lib/", new byte[0]),
                new Item(SERVICE, text("lib.Other\n")), new Item("图像.bin", new byte[]{0, -1, 10})};
        var input = directory.resolve("before.jar");
        var output = directory.resolve("after.jar");
        var source = archive(items);
        Files.write(input, source);
        try (var jar = JarArchive.read(source)) {
            assertEquals(2, jar.classes().size());
            assertArrayEquals(ORIGINAL, jar.classes().get("lib.Target"));
            jar.write(output, Map.of("lib.Target", PATCHED));
        }
        try (var before = new ZipFile(input.toFile()); var after = new ZipFile(output.toFile())) {
            assertEquals(before.getComment(), after.getComment());
            assertEquals(Arrays.stream(items).map(Item::name).toList(), after.stream().map(ZipEntry::getName).toList());
            for (var item : items) {
                var a = before.getEntry(item.name);
                var b = after.getEntry(item.name);
                assertEquals(a.getMethod(), b.getMethod());
                assertEquals(a.getTime(), b.getTime());
                assertEquals(a.getComment(), b.getComment());
                assertArrayEquals(a.getExtra(), b.getExtra());
                try (var stream = after.getInputStream(b)) {
                    assertArrayEquals(item.name.equals(TARGET) ? PATCHED : item.data, stream.readAllBytes());
                }
            }
        }
        try (var loader = new URLClassLoader(new java.net.URL[]{output.toUri().toURL()})) {
            assertEquals(30000, loader.loadClass("lib.Target").getMethod("read").invoke(null));
            assertEquals(7, loader.loadClass("lib.Other").getMethod("read").invoke(null));
        }
    }

    @Test
    void rejectsMissingRenamedAndMalformedReplacementsBeforePublishing() throws Exception {
        var output = directory.resolve("new.jar");
        try (var jar = JarArchive.read(archive(new Item(TARGET, ORIGINAL)))) {
            assertThrows(IOException.class, () -> jar.write(output, Map.of("absent", PATCHED)));
            assertThrows(IOException.class, () -> jar.write(output, Map.of("lib.Target", code("Wrong", 7))));
            assertThrows(IOException.class, () -> jar.write(output, Map.of("lib.Target", new byte[]{1})));
            assertFalse(Files.exists(output));
            Files.writeString(output, "keep");
            assertThrows(java.nio.file.FileAlreadyExistsException.class,
                    () -> jar.write(output, Map.of("lib.Target", PATCHED)));
            assertEquals("keep", Files.readString(output));
        }
        try (var files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void signedInputsAreReadOnly() throws Exception {
        var field = new Item(TARGET, ORIGINAL);
        for (String signer : new String[]{"KEY.SF", "KEY.rsa", "k.dsa", "k.ec", "sig-abc"}) {
            try (var jar = JarArchive.read(archive(field, new Item("META-INF/" + signer, text("signature"))))) {
                assertArrayEquals(ORIGINAL, jar.classes().get("lib.Target"));
                assertThrows(IOException.class, () -> jar.validate(Map.of("lib.Target", PATCHED)), signer);
                assertThrows(IOException.class, () -> jar.write(directory.resolve("new.jar"), jar.classes()));
            }
        }
        var manifest = text("Manifest-Version: 1.0\r\n\r\nName: " + TARGET + "\r\nSHA-256-Digest: AQ==\r\n\r\n");
        try (var jar = JarArchive.read(archive(new Item(MANIFEST, manifest), field))) {
            assertThrows(IOException.class, () -> jar.validate(jar.classes()));
        }
        assertFalse(Files.exists(directory.resolve("new.jar")));
    }

    @Test
    void preservesUnrelatedVersionedClassesAndRefusesPartialVersions() throws Exception {
        String versioned = "META-INF/versions/17/" + TARGET;
        var manifest = text("Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n");
        var other = code("lib.Other", 7);
        var branch = code("lib.Target", 42);
        var input = archive(new Item(MANIFEST, manifest), new Item(TARGET, ORIGINAL),
                new Item(versioned, branch), new Item("lib/Other.class", other));
        var result = directory.resolve("result.jar");
        try (var jar = JarArchive.read(input)) {
            assertEquals(2, jar.classes().size());
            assertThrows(IOException.class, () -> jar.validate(Map.of("lib.Target", PATCHED)));
            assertThrows(IOException.class, () -> jar.write(result, Map.of("lib.Target", PATCHED)));
            assertFalse(Files.exists(result));
            jar.write(result, Map.of("lib.Target", ORIGINAL, "lib.Other", code("lib.Other", -1)));
        }
        try (var after = new ZipFile(result.toFile());
             var base = after.getInputStream(after.getEntry(TARGET));
             var runtime = after.getInputStream(after.getEntry(versioned))) {
            assertArrayEquals(ORIGINAL, base.readAllBytes());
            assertArrayEquals(branch, runtime.readAllBytes());
        }
    }

    @Test
    void rejectsUnsafeNamesAndDuplicatesEvenForResources() throws Exception {
        for (var entry : new String[]{"../escape", "/root", "lib/../../escape", "lib/./name", "C:/escape",
                "dir\\bad", "lib//item", "dir/.."}) {
            var input = archive(new Item(TARGET, ORIGINAL), new Item(entry, text("data")));
            assertThrows(IOException.class, () -> JarArchive.read(input), entry);
        }
        var input = archive(new Item(TARGET, ORIGINAL), new Item("alpha", new byte[0]), new Item("bravo", new byte[0]));
        replace(input, "bravo", "alpha");
        assertThrows(IOException.class, () -> JarArchive.read(input));
        assertThrows(IOException.class, () -> JarArchive.read(archive(new Item("wrong.class", ORIGINAL))));
    }

    private static void replace(byte[] data, String original, String replacement) {
        int size = original.length();
        for (int i = 0; i <= data.length - size; i++) {
            if (Arrays.equals(data, i, i + size, text(original), 0, size)) {
                System.arraycopy(text(replacement), 0, data, i, size);
            }
        }
    }

    @Test
    void rewritesTheApplicationClassAtItsOriginalLocation() throws IOException {
        var nested = archive(new Item(TARGET, ORIGINAL));
        for (String root : new String[]{"BOOT-INF/", "WEB-INF/"}) {
            var path = root + "classes/" + TARGET;
            var dependency = root + "lib/nested.jar";
            var result = directory.resolve(root.substring(0, 3) + ".jar");
            var item = new Item(path, ORIGINAL);
            try (var jar = JarArchive.read(archive(item, new Item(dependency, nested)))) {
                assertArrayEquals(ORIGINAL, jar.classes().get("lib.Target"));
                jar.write(result, Map.of("lib.Target", PATCHED));
            }
            try (var after = new ZipFile(result.toFile());
                 var app = after.getInputStream(after.getEntry(path));
                 var library = after.getInputStream(after.getEntry(dependency))) {
                assertArrayEquals(PATCHED, app.readAllBytes());
                assertArrayEquals(nested, library.readAllBytes());
                assertNull(after.getEntry(TARGET));
            }
            assertThrows(IOException.class, () -> JarArchive.read(archive(item, new Item(TARGET, ORIGINAL))));
        }
    }

    @Test
    void aDamagedClassOrResourceCannotBecomeAValidLookingOutput() throws IOException {
        var invalid = archive(new Item("lib/", new byte[0]), new Item(TARGET, ORIGINAL));
        replace(invalid, "read", "fake");
        assertThrows(IOException.class, () -> JarArchive.read(invalid));
        var data = archive(new Item(TARGET, ORIGINAL), new Item("asset", text("magic")));
        replace(data, "magic", "wrong");
        try (var jar = JarArchive.read(data)) {
            var output = directory.resolve("bad.jar");
            assertThrows(IOException.class, () -> jar.write(output, Map.of("lib.Target", PATCHED)));
            assertFalse(Files.exists(output));
        }
        try (var files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void launchersBeforeTheZipRemainScannableButCannotBeLostDuringARewrite() throws IOException {
        var prefix = text("#!/bin/sh\nexit 0\n");
        var payload = archive(new Item(TARGET, ORIGINAL));
        var combined = Arrays.copyOf(prefix, prefix.length + payload.length);
        System.arraycopy(payload, 0, combined, prefix.length, payload.length);
        var output = directory.resolve("launcher.jar");
        try (var jar = JarArchive.read(combined)) {
            assertArrayEquals(ORIGINAL, jar.classes().get("lib.Target"));
            assertThrows(IOException.class, () -> jar.validate(Map.of("lib.Target", PATCHED)));
            assertThrows(IOException.class, () -> jar.write(output, Map.of("lib.Target", PATCHED)));
            assertFalse(Files.exists(output));
        }
    }
}
