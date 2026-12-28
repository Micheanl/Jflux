package io.jflux.cli;

import io.jflux.core.Weaver;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class Main {
    private static final String USAGE = """
            Usage: java -jar cli.jar <command>
              hash   <original.class>
              apply  <original.class> <template.class> <output.class> --expect <sha256>
              bundle <original.class> <template.class> <patch.zip>    --expect <sha256>
              hash   <class-dir>
              apply  <class-dir> <constants.class> <output-dir> --expect <sha256> [--sources <source-dir>]
              bundle <class-dir> <constants.class> <patch.zip>  --expect <sha256> [--sources <source-dir>]
            """;

    private Main() {}

    public static void main(String[] args) {
        int status = run(args, System.out, System.err);
        if (status != 0) System.exit(status);
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length == 1 && (args[0].equals("--help") || args[0].equals("-h"))) {
                out.print(USAGE);
                return 0;
            }
            if (args.length == 2 && args[0].equals("hash")) {
                var input = Path.of(args[1]);
                out.println(Files.isDirectory(input) ? Batch.read(input).digest() : hash(Files.readAllBytes(input)));
                return 0;
            }
            boolean sources = args.length == 8 && args[6].equals("--sources");
            if ((args.length != 6 && !sources) || !(args[0].equals("apply") || args[0].equals("bundle"))
                    || !args[4].equals("--expect")) {
                err.print(USAGE);
                return 2;
            }
            if (!args[5].matches("[0-9a-fA-F]{64}")) {
                err.println("Expected a 64-digit hexadecimal SHA-256 digest");
                return 2;
            }
            var input = Path.of(args[1]);
            if (Files.isDirectory(input)) {
                var batch = Batch.read(input);
                if (!batch.digest().equalsIgnoreCase(args[5])) {
                    err.println("SHA-256 mismatch for " + input);
                    return 1;
                }
                batch.write(Path.of(args[3]), Files.readAllBytes(Path.of(args[2])),
                        args[0].equals("bundle"), sources ? Path.of(args[7]) : null);
                return 0;
            }
            if (sources) throw new IllegalArgumentException("--sources requires a class directory");
            byte[] original = Files.readAllBytes(input);
            if (!hash(original).equalsIgnoreCase(args[5])) {
                err.println("SHA-256 mismatch for " + args[1]);
                return 1;
            }
            byte[] patched = Weaver.apply(original, Files.readAllBytes(Path.of(args[2])));
            write(Path.of(args[3]), original, patched, args[0].equals("bundle"));
            return 0;
        } catch (FileAlreadyExistsException e) {
            err.println("Refusing to overwrite " + e.getFile());
        } catch (NoSuchFileException e) {
            err.println("Path not found: " + e.getFile());
        } catch (IOException | NoSuchAlgorithmException | RuntimeException | LinkageError e) {
            err.println("JFlux: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        return 1;
    }

    private static String hash(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void write(Path path, byte[] original, byte[] patched, boolean bundle) throws IOException {
        var stream = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
        try (stream) {
            if (bundle) {
                try (var zip = new ZipOutputStream(stream)) {
                    entry(zip, "original.class", original);
                    entry(zip, "patched.class", patched);
                }
            } else {
                stream.write(patched);
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(path);
            throw e;
        }
    }

    static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }
}
