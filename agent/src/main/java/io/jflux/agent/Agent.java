package io.jflux.agent;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class Agent implements ClassFileTransformer {
    private final String target;
    private final byte[] original;
    private final byte[] patched;

    Agent(String archive) throws IOException {
        try (var zip = new ZipFile(archive)) {
            original = read(zip, "original.class");
            patched = read(zip, "patched.class");
            if (zip.size() != 2) {
                throw new IOException("Expected only original.class and patched.class in " + archive);
            }
        }
        var format = ClassFile.of();
        target = format.parse(original).thisClass().asInternalName();
        var replacement = format.parse(patched).thisClass().asInternalName();
        if (!target.equals(replacement)) {
            throw new IllegalArgumentException("Cannot replace " + target + " with " + replacement);
        }
    }

    public static void premain(String args, Instrumentation instrumentation) throws IOException {
        if (args == null || args.isBlank()) {
            throw new IllegalArgumentException("Usage: -javaagent:agent.jar=path/to/patch.zip");
        }
        if (args.startsWith("batch=")) BatchAgent.install(args.substring(6), instrumentation);
        else instrumentation.addTransformer(new Agent(args));
    }

    static byte[] read(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) {
            throw new IOException("Missing " + name + " in " + zip.getName());
        }
        return read(zip, entry);
    }

    static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        try (var in = zip.getInputStream(entry)) {
            long size = entry.getSize();
            if (size >= 0 && size <= 8192) {
                byte[] bytes = new byte[(int) size];
                if (in.readNBytes(bytes, 0, bytes.length) == size && in.read() == -1) return bytes;
            } else {
                byte[] bytes = in.readAllBytes();
                if (size < 0 || bytes.length == size) return bytes;
            }
            throw new IOException("Wrong size for " + entry.getName());
        }
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> old,
                            ProtectionDomain domain, byte[] bytes) {
        if (!target.equals(name)) {
            return null;
        }
        return replace(module, loader, name, old, domain, bytes, original, patched);
    }

    static byte[] replace(Module module, ClassLoader loader, String name, Class<?> old, ProtectionDomain domain,
                          byte[] bytes, byte[] original, byte[] patched) {
        var source = domain == null ? null : domain.getCodeSource();
        if (module == null || module.isNamed() || loader != ClassLoader.getSystemClassLoader()
                || old != null || source == null || source.getCodeSigners() != null
                || source.getCertificates() != null) {
            System.err.println("JFlux skipped " + name + " due to its loading context or signature");
            return null;
        }
        if (!Arrays.equals(original, bytes)) {
            System.err.println("JFlux skipped " + name + " because its original bytes changed");
            return null;
        }
        return patched.clone();
    }
}
