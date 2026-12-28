package io.jflux.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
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
