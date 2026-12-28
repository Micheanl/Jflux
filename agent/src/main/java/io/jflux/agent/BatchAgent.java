package io.jflux.agent;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.JarURLConnection;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;

final class BatchAgent implements ClassFileTransformer {
    private record Pair(byte[] original, byte[] patched) {}

    private final Map<String, Pair> entries = new HashMap<>();

    BatchAgent(String archive) throws IOException {
        var format = ClassFile.of();
        try (var zip = new ZipFile(archive)) {
            var files = zip.entries();
            while (files.hasMoreElements()) {
                var path = files.nextElement().getName();
                if (!path.startsWith("original/") || !path.endsWith(".class")) continue;
                String resource = path.substring("original/".length());
                String name = resource.substring(0, resource.length() - ".class".length());
                var before = Agent.read(zip, path);
                var after = Agent.read(zip, "patched/".concat(resource));
                if (!name.equals(format.parse(before).thisClass().asInternalName())
                        || !name.equals(format.parse(after).thisClass().asInternalName())
                        || entries.put(name, new Pair(before, after)) != null) {
                    throw new IOException("Invalid batch entry " + path);
                }
            }
            if (entries.isEmpty() || entries.size() * 2 != zip.size()) {
                throw new IOException("Expected original and patched class pairs in " + archive);
            }
        }
    }

    static void install(String path, Instrumentation instrumentation) throws IOException {
        var batch = new BatchAgent(path);
        var loader = ClassLoader.getSystemClassLoader();
        if (!batch.matches(loader)) {
            System.err.println("JFlux skipped the batch because the class path changed");
            return;
        }
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (type.getClassLoader() == loader && batch.entries.containsKey(type.getName().replace('.', '/'))) {
                System.err.println("JFlux skipped the batch because " + type.getName() + " was already loaded");
                return;
            }
        }
        instrumentation.addTransformer(batch);
    }

    boolean matches(ClassLoader loader) throws IOException {
        for (var entry : entries.entrySet()) {
            var name = entry.getKey();
            int slash = name.lastIndexOf('/');
            if (slash > 0) {
                var pkg = name.substring(0, slash).replace('/', '.');
                for (var module : ModuleLayer.boot().modules()) {
                    if (module.getClassLoader() == loader && module.getPackages().contains(pkg)) return false;
                }
            }
            var resource = loader.getResource(name.concat(".class"));
            if (resource == null) return false;
            var connection = resource.openConnection();
            if (!resource.getProtocol().equals("file") && !(connection instanceof JarURLConnection)) return false;
            try (var in = connection.getInputStream()) {
                if (!Arrays.equals(in.readAllBytes(), entry.getValue().original)) return false;
                if (connection instanceof JarURLConnection jar && jar.getJarEntry().getCodeSigners() != null) return false;
            }
        }
        return true;
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> old,
                            ProtectionDomain domain, byte[] bytes) {
        var pair = entries.get(name);
        return pair == null ? null : Agent.replace(module, loader, name, old, domain, bytes, pair.original, pair.patched);
    }
}
