package io.jflux.agent;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.JarURLConnection;
import java.net.URL;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

final class BatchAgent implements ClassFileTransformer {
    private record Pair(byte[] original, byte[] patched) {}

    private final Map<String, Pair> entries = new HashMap<>();

    BatchAgent(String archive) throws IOException {
        var format = ClassFile.of();
        try (var zip = new ZipFile(archive)) {
            var files = zip.entries();
            while (files.hasMoreElements()) {
                var file = files.nextElement();
                var path = file.getName();
                if (!path.startsWith("original/") || !path.endsWith(".class")) continue;
                String resource = path.substring("original/".length());
                String name = resource.substring(0, resource.length() - ".class".length());
                var before = Agent.read(zip, file);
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

    private record LocalJar(JarFile jar, String prefix, String fragment) {
        boolean contains(URL resource, String path) {
            return resource.getProtocol().equals("jar") && resource.getFile().equals(prefix.concat(path))
                    && Objects.equals(fragment, resource.getRef());
        }

        boolean matches(String path, byte[] expected) throws IOException {
            var item = jar.getJarEntry(path);
            if (item == null) return false;
            try (var in = jar.getInputStream(item)) {
                return Arrays.equals(in.readAllBytes(), expected) && item.getCodeSigners() == null;
            }
        }
    }

    boolean matches(ClassLoader loader) throws IOException {
        var modules = new HashSet<String>();
        for (var module : ModuleLayer.boot().modules()) {
            if (module.getClassLoader() == loader) modules.addAll(module.getPackages());
        }
        LocalJar last = null;
        for (var entry : entries.entrySet()) {
            var name = entry.getKey();
            int slash = name.lastIndexOf('/');
            if (slash > 0 && modules.contains(name.substring(0, slash).replace('/', '.'))) return false;
            String path = name.concat(".class");
            var resource = loader.getResource(path);
            if (resource == null) return false;
            if (last != null && last.contains(resource, path)) {
                if (!last.matches(path, entry.getValue().original)) return false;
                continue;
            }
            var connection = resource.openConnection();
            if (!resource.getProtocol().equals("file") && !(connection instanceof JarURLConnection)) return false;
            try (var in = connection.getInputStream()) {
                if (!Arrays.equals(in.readAllBytes(), entry.getValue().original)) return false;
                if (connection instanceof JarURLConnection jar) {
                    if (jar.getJarEntry().getCodeSigners() != null) return false;
                    String file = resource.getFile();
                    if (jar.getUseCaches() && file.startsWith("file:") && file.endsWith("!/".concat(path))
                            && loader.getClass().getModule() == Object.class.getModule()) {
                        last = new LocalJar(jar.getJarFile(), file.substring(0, file.length() - path.length()),
                                resource.getRef());
                    }
                }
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
