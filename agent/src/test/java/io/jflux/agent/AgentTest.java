package io.jflux.agent;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.CertificateFactory;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class AgentTest {
    private static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();
    private static final Module MODULE = SYSTEM.getUnnamedModule();
    private static final String NAME = "sample/Target";
    private static final byte[] ORIGINAL = fixture(NAME, 1);
    private static final byte[] PATCHED = fixture(NAME, 2);

    @TempDir
    Path directory;

    private static byte[] fixture(String name, int value) {
        return ClassFile.of().build(ClassDesc.ofInternalName(name), builder ->
                builder.withMethodBody("value", MethodTypeDesc.ofDescriptor("()I"),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.loadConstant(value).ireturn()));
    }

    private Agent load(byte[] replacement) throws IOException {
        var path = directory.resolve("补丁 sample.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("original.class"));
            zip.write(ORIGINAL);
            if (replacement != null) {
                zip.putNextEntry(new ZipEntry("patched.class"));
                zip.write(replacement);
            }
        }
        return new Agent(path.toString());
    }

    @Test
    void rejectsIncorrectUncompressedSizesBeforeInstalling() throws IOException {
        var path = directory.resolve("wrong-size.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String name : List.of("original.class", "patched.class")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(ORIGINAL);
                zip.closeEntry();
            }
        }
        var archive = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        int directoryStart = archive.getInt(archive.limit() - ZipEntry.ENDHDR + ZipEntry.ENDOFF);
        for (int size : new int[]{ORIGINAL.length - 1, ORIGINAL.length + 1, 8193}) {
            archive.putInt(directoryStart + ZipEntry.CENLEN, size);
            Files.write(path, archive.array());
            assertThrows(IOException.class, () -> new Agent(path.toString()));
        }
    }

    @Test
    void rejectsExtraEntriesEvenWhenBothClassesAreValid() throws IOException {
        var path = directory.resolve("extra.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String name : List.of("original.class", "patched.class", "extra.class")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(ORIGINAL);
            }
        }
        assertThrows(IOException.class, () -> new Agent(path.toString()));
    }

    @Test
    void rejectsMalformedReplacementBeforeInstallation() {
        assertThrows(IllegalArgumentException.class, () -> load(new byte[]{1, 2, 3}));
    }

    private ProtectionDomain domain(CodeSigner... signers) throws IOException {
        var source = new CodeSource(directory.toUri().toURL(), signers.length == 0 ? null : signers);
        return new ProtectionDomain(source, null);
    }

    @Test
    void replacesOnlyTheExactOriginalAndReturnsIndependentCopies() throws IOException {
        var agent = load(PATCHED);
        var domain = domain();
        var first = agent.transform(MODULE, SYSTEM, NAME, null, domain, ORIGINAL);
        var second = agent.transform(MODULE, SYSTEM, NAME, null, domain, ORIGINAL);
        assertArrayEquals(PATCHED, first);
        assertArrayEquals(PATCHED, second);
        assertNotSame(first, second);
        assertNull(agent.transform(MODULE, SYSTEM, NAME, null, domain, PATCHED));
        assertNull(agent.transform(MODULE, SYSTEM, "sample/Other", null, domain, ORIGINAL));
    }

    @Test
    void skipsUnsupportedContextsAndSignedClasses() throws Exception {
        var agent = load(PATCHED);
        var domain = domain();
        assertNull(agent.transform(MODULE, SYSTEM, NAME, null, null, ORIGINAL));
        assertNull(agent.transform(MODULE, SYSTEM, NAME, AgentTest.class, domain, ORIGINAL));
        assertNull(agent.transform(Object.class.getModule(), SYSTEM, NAME, null, domain, ORIGINAL));
        assertNull(agent.transform(MODULE, ClassLoader.getPlatformClassLoader(), NAME, null, domain, ORIGINAL));
        var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of());
        assertNull(agent.transform(MODULE, SYSTEM, NAME, null, domain(new CodeSigner(path, null)), ORIGINAL));
    }

    @Test
    void rejectsMissingEntriesAndWrongClassNames() {
        var missing = assertThrows(IOException.class, () -> load(null));
        assertTrue(missing.getMessage().contains("patched.class"));
        var mismatch = assertThrows(IllegalArgumentException.class, () -> load(fixture("sample/Other", 2)));
        assertTrue(mismatch.getMessage().contains("sample/Other"));
    }
}
