package io.jflux.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BatchAgentTest {
    @TempDir Path temp;

    private static final String FIRST = Agent.class.getName().replace('.', '/');
    private static final String SECOND = BatchAgentTest.class.getName().replace('.', '/');

    private byte[] bytes(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream("/" + name + ".class")) {
            return stream.readAllBytes();
        }
    }

    private BatchAgent agent(Map<String, String> entries) throws IOException {
        var path = Files.createTempFile(temp, "batch", ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey() + ".class"));
                out.write(bytes(entry.getValue()));
                out.closeEntry();
            }
        }
        return new BatchAgent(path.toString());
    }

    @Test
    void rejectsPartialArchivesAndNameSubstitutions() throws Exception {
        assertThrows(IOException.class, () -> agent(Map.of("original/" + FIRST, FIRST)));
        assertThrows(IOException.class, () -> agent(Map.of("patched/" + FIRST, FIRST)));
        assertThrows(IOException.class, () -> agent(Map.of("original/" + FIRST, FIRST, "patched/" + FIRST, SECOND)));
        assertThrows(IOException.class, () -> agent(Map.of()));
    }

    private URL jar(Map<String, String> types) throws IOException {
        var path = Files.createTempFile(temp, "third party ", ".jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var type : types.entrySet()) {
                zip.putNextEntry(new ZipEntry(type.getKey() + ".class"));
                zip.write(bytes(type.getValue()));
                zip.closeEntry();
            }
        }
        return path.toUri().toURL();
    }

    private static boolean matches(BatchAgent agent, URL... urls) throws IOException {
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            return agent.matches(loader);
        }
    }

    @Test
    void checksEveryJarEntryAndRespectsTheClassPathOrder() throws Exception {
        var agent = agent(Map.of("original/" + FIRST, FIRST, "patched/" + FIRST, FIRST,
                "original/" + SECOND, SECOND, "patched/" + SECOND, SECOND));
        var complete = jar(Map.of(FIRST, FIRST, SECOND, SECOND));
        var left = jar(Map.of(FIRST, FIRST));
        var right = jar(Map.of(SECOND, SECOND));
        assertTrue(matches(agent, complete));
        assertTrue(matches(agent, left, right));
        assertFalse(matches(agent, left));
        for (String name : new String[]{FIRST, SECOND}) {
            var stale = jar(Map.of(name, name.equals(FIRST) ? SECOND : FIRST));
            assertFalse(matches(agent, stale, complete));
            assertTrue(matches(agent, complete, stale));
        }
        assertFalse(matches(agent, jar(Map.of(FIRST, FIRST, SECOND, FIRST))));
        assertFalse(matches(agent, jar(Map.of(FIRST, SECOND, SECOND, SECOND))));
    }

    @Test
    void preflightsEveryClassAndRechecksItsDefinition() throws Exception {
        var agent = agent(Map.of("original/" + FIRST, FIRST, "patched/" + FIRST, FIRST,
                "original/" + SECOND, SECOND, "patched/" + SECOND, SECOND));
        var system = ClassLoader.getSystemClassLoader();
        assertTrue(agent.matches(getClass().getClassLoader()));
        assertFalse(agent.matches(new ClassLoader(getClass().getClassLoader()) {
            @Override public URL getResource(String name) {
                return name.equals(SECOND + ".class") ? null : super.getResource(name);
            }
        }));
        var module = system.getUnnamedModule();
        var source = new CodeSource(temp.toUri().toURL(), (Certificate[]) null);
        var domain = new ProtectionDomain(source, null);
        var before = bytes(FIRST);
        var copy = agent.transform(module, system, FIRST, null, domain, before);
        assertArrayEquals(before, copy);
        assertNotSame(copy, before);
        assertNull(agent.transform(module, system, SECOND, null, domain, before));
        assertNull(agent.transform(module, system, null, null, domain, before));
        assertNull(agent.transform(module, system, FIRST, Agent.class, domain, before));
    }
}
