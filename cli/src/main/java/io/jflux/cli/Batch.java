package io.jflux.cli;

import io.jflux.core.Constants;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipOutputStream;

record Batch(Map<String, byte[]> classes) {
    static Batch read(Path root) throws IOException {
        var classes = new TreeMap<String, byte[]>();
        var format = ClassFile.of();
        try (var paths = Files.walk(root)) {
            for (var path : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Expected regular class file " + path);
                }
                var bytes = Files.readAllBytes(path);
                String name = format.parse(bytes).thisClass().asInternalName().replace('/', '.');
                if (!root.relativize(path).equals(Path.of(resource(name))) || classes.put(name, bytes) != null) {
                    throw new IOException("Wrong or duplicate class path " + path);
                }
            }
        }
        if (classes.isEmpty()) throw new IOException("No classes in " + root);
        return new Batch(classes);
    }

    String digest() throws NoSuchAlgorithmException {
        var tree = MessageDigest.getInstance("SHA-256");
        var item = MessageDigest.getInstance("SHA-256");
        classes.forEach((name, bytes) -> {
            tree.update(resource(name).getBytes(StandardCharsets.UTF_8));
            tree.update((byte) 0);
            tree.update(item.digest(bytes));
        });
        return HexFormat.of().formatHex(tree.digest());
    }

    void write(Path output, byte[] template, boolean bundle, Path sources) throws IOException {
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(output.toString());
        var patched = sources == null ? Constants.apply(classes, template) : Constants.rebuild(classes, template, sources);
        var parent = output.toAbsolutePath().getParent();
        var temp = bundle ? Files.createTempFile(parent, ".jflux-", ".zip")
                : Files.createTempDirectory(parent, ".jflux-");
        try {
            if (bundle) {
                try (var zip = new ZipOutputStream(Files.newOutputStream(temp))) {
                    for (var name : classes.keySet()) {
                        if (Arrays.equals(classes.get(name), patched.get(name))) continue;
                        Main.entry(zip, "original/" + resource(name), classes.get(name));
                        Main.entry(zip, "patched/" + resource(name), patched.get(name));
                    }
                }
            } else {
                for (var name : classes.keySet()) {
                    var path = temp.resolve(resource(name));
                    Files.createDirectories(path.getParent());
                    Files.write(path, patched.get(name));
                }
            }
            Files.move(temp, output);
        } catch (IOException | RuntimeException e) {
            try (var paths = Files.walk(temp)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
            throw e;
        }
    }

    private static String resource(String name) {
        return name.replace('.', '/') + ".class";
    }
}
