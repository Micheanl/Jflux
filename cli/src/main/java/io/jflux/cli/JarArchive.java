package io.jflux.cli;

import java.io.Closeable;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class JarArchive implements Closeable {
    private static final String VERSIONS = "META-INF/versions/";
    private final ZipFile file;
    private final Map<String, String> classNames = new HashMap<>();
    private final Set<String> versioned = new HashSet<>();
    private final Map<String, byte[]> classes = new LinkedHashMap<>();
    private String readOnly;

    private JarArchive(ZipFile file) throws IOException {
        this.file = file;
        var names = new HashSet<String>();
        var entries = file.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            var path = entry.getName();
            if (!names.add(path)) throw new IOException("Duplicate JAR entry " + path);
            if (path.isEmpty() || path.startsWith("/") || path.indexOf(':') == 1 || path.contains("//")
                    || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
                throw new IOException("Unsafe JAR entry " + path);
            }
            for (var part : path.split("/")) {
                if (part.equals(".") || part.equals("..")) throw new IOException("Unsafe JAR entry " + path);
            }
            path = resource(path);
            if (path.regionMatches(true, 0, "META-INF/", 0, 9)) {
                if (path.equals(entry.getName())) checkSignature(entry);
                if (path.startsWith(VERSIONS) && path.endsWith(".class")) {
                    int slash = path.indexOf('/', VERSIONS.length());
                    if (slash >= 0) versioned.add(resource(path.substring(slash + 1)));
                }
                continue;
            }
            if (!path.endsWith(".class")) continue;
            byte[] bytes = readClass(entry);
            var name = path.substring(0, path.length() - 6).replace('/', '.');
            if (!path.equals(name.replace('.', '/') + ".class")) throw new IOException("Invalid class path " + path);
            checkName(name, bytes);
            if (classes.put(name, bytes) != null) throw new IOException("Ambiguous class " + name);
            classNames.put(entry.getName(), name);
        }
    }

    private byte[] readClass(ZipEntry entry) throws IOException {
        if (entry.getSize() > Integer.MAX_VALUE) throw new IOException("Class too large " + entry.getName());
        try (var in = file.getInputStream(entry)) {
            var bytes = in.readNBytes((int) entry.getSize());
            if (bytes.length != entry.getSize() || in.read() != -1 || crc(bytes) != entry.getCrc()) {
                throw new IOException("Damaged class " + entry.getName());
            }
            return bytes;
        }
    }

    private static long crc(byte[] bytes) {
        var crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    private static String resource(String path) {
        if (path.startsWith("BOOT-INF/classes/")) return path.substring("BOOT-INF/classes/".length());
        if (path.startsWith("WEB-INF/classes/")) return path.substring("WEB-INF/classes/".length());
        return path;
    }

    private void checkSignature(ZipEntry entry) throws IOException {
        String name = entry.getName().substring(9).toUpperCase(Locale.ROOT);
        if (name.contains("/")) return;
        if (name.equals("MANIFEST.MF")) {
            try (var in = file.getInputStream(entry)) {
                var manifest = new Manifest(in);
                if (!signed(manifest.getMainAttributes())
                        && manifest.getEntries().values().stream().noneMatch(JarArchive::signed)) return;
            }
        } else if (!(name.startsWith("SIG-") || name.endsWith(".SF") || name.endsWith(".RSA")
                || name.endsWith(".DSA") || name.endsWith(".EC"))) return;
        readOnly = "Cannot modify a signed JAR: " + entry.getName();
    }

    private static boolean signed(Attributes attributes) {
        for (var key : attributes.keySet()) {
            String name = key.toString().toUpperCase(Locale.ROOT);
            if (name.equals("SIGNATURE-VERSION") || name.endsWith("-DIGEST")
                    || name.contains("-DIGEST-MANIFEST")) return true;
        }
        return false;
    }

    static JarArchive read(byte[] input) throws IOException {
        var path = Files.createTempFile("jflux-", ".jar");
        ZipFile zip = null;
        try {
            Files.write(path, input);
            zip = new ZipFile(path.toFile(), ZipFile.OPEN_READ | ZipFile.OPEN_DELETE);
            var archive = new JarArchive(zip);
            if (ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).getInt() != ZipEntry.LOCSIG) {
                archive.readOnly = "Cannot modify a JAR with a launcher prefix";
            }
            return archive;
        } catch (IOException | RuntimeException | Error failure) {
            if (zip == null) Files.deleteIfExists(path);
            else zip.close();
            throw failure;
        }
    }

    Map<String, byte[]> classes() {
        return Collections.unmodifiableMap(classes);
    }

    private static void checkName(String name, byte[] bytes) throws IOException {
        try {
            if (!ClassFile.of().parse(bytes).thisClass().asInternalName().equals(name.replace('.', '/'))) {
                throw new IOException("Wrong internal class name for " + name);
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid class " + name, e);
        }
    }

    void validate(Map<String, byte[]> patched) throws IOException {
        if (readOnly != null) throw new IOException(readOnly);
        for (var patch : patched.entrySet()) {
            var name = patch.getKey();
            var original = classes.get(name);
            if (original == null) throw new IOException("Missing JAR class " + name);
            if (Arrays.equals(original, patch.getValue())) continue;
            if (versioned.contains(name.replace('.', '/') + ".class")) {
                throw new IOException("Cannot edit only the base class in a multi-release JAR: " + name);
            }
            checkName(name, patch.getValue());
        }
    }

    void write(Path output, Map<String, byte[]> patched) throws IOException {
        validate(patched);
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(output.toString());
        var staged = Files.createTempFile(output.toAbsolutePath().getParent(), ".jflux-", ".jar");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(staged))) {
                zip.setComment(file.getComment());
                var entries = file.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var name = classNames.get(entry.getName());
                    copy(zip, entry, name == null ? null : patched.getOrDefault(name, classes.get(name)));
                }
            }
            Files.move(staged, output);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private void copy(ZipOutputStream zip, ZipEntry entry, byte[] bytes) throws IOException {
        var copy = new ZipEntry(entry);
        if (bytes != null && entry.getMethod() == ZipEntry.STORED) {
            copy.setSize(bytes.length);
            copy.setCompressedSize(bytes.length);
            copy.setCrc(crc(bytes));
        }
        zip.putNextEntry(copy);
        if (bytes != null) {
            zip.write(bytes);
        } else {
            try (var in = file.getInputStream(entry)) {
                in.transferTo(zip);
            }
        }
        zip.closeEntry();
        if (bytes == null && (copy.getSize() != entry.getSize() || copy.getCrc() != entry.getCrc())) {
            throw new IOException("Damaged JAR resource " + entry.getName());
        }
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
