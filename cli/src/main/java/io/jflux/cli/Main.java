package io.jflux.cli;

import io.jflux.core.Constants;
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
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class Main {
    private static final String USAGE = """
            Usage: java -jar cli.jar <command>
              hash   <input>
              scan   <input.jar|class-dir> <constants.class>
              apply  <input> <template.class> <output>    --expect <sha256> [--sources <source-dir>]
              bundle <input> <template.class> <patch.zip> --expect <sha256> [--sources <source-dir>]
              Use --uses <review.txt> instead of --expect for reviewed constant sites.
              Input may be a class file, a class directory or a JAR.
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
            boolean scan = args.length == 3 && args[0].equals("scan");
            boolean reviewed = args.length == 6 && args[4].equals("--uses");
            boolean sources = args.length == 8 && args[6].equals("--sources");
            if (!scan && ((args.length != 6 && !sources) || !(args[0].equals("apply") || args[0].equals("bundle"))
                    || !(reviewed || args[4].equals("--expect")))) {
                err.print(USAGE);
                return 2;
            }
            if (!scan && !reviewed && !args[5].matches("[0-9a-fA-F]{64}")) {
                err.println("Expected a 64-digit hexadecimal SHA-256 digest");
                return 2;
            }
            var input = Path.of(args[1]);
            boolean directory = Files.isDirectory(input);
            var batch = directory ? Batch.read(input) : null;
            byte[] data = directory ? null : Files.readAllBytes(input);
            var digest = directory ? batch.digest() : hash(data);
            if (!scan && !reviewed && !digest.equalsIgnoreCase(args[5])) {
                err.println("SHA-256 mismatch for " + input);
                return 1;
            }
            var template = Files.readAllBytes(Path.of(args[2]));
            var review = scan || reviewed ? new Review(digest, hash(template)) : null;
            var selected = reviewed ? review.read(Path.of(args[5])) : null;
            boolean archive = !directory && input.toString().toLowerCase(Locale.ROOT).endsWith(".jar");
            if (!directory && !archive) {
                if (scan || reviewed || sources) throw new IllegalArgumentException("Expected a JAR or class directory");
                write(Path.of(args[3]), data, Weaver.apply(data, template), args[0].equals("bundle"));
                return 0;
            }
            try (var jar = archive ? JarArchive.read(data) : null) {
                if (jar != null) batch = new Batch(jar.classes());
                var classes = batch.classes();
                if (scan) {
                    review.print(out, Constants.scan(classes, template));
                    return 0;
                }
                var result = reviewed ? Constants.apply(classes, template, selected)
                        : sources ? Constants.rebuild(classes, template, Path.of(args[7]))
                        : Weaver.applyAll(classes, template);
                var output = Path.of(args[3]);
                boolean bundle = args[0].equals("bundle");
                if (jar != null && !bundle) jar.write(output, result);
                else {
                    if (jar != null) jar.validate(result);
                    batch.write(output, result, bundle);
                }
            }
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
