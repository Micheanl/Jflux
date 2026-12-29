import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BatchStartup {
    private static void compile(Path classes, int count, int increment) throws IOException {
        Files.createDirectory(classes);
        var types = new StringBuilder();
        var checks = new StringBuilder();
        for (int i = 0; i < count; i++) {
            types.append("class Term").append(i).append(" { static int read() { return ")
                    .append(i + increment).append("; } }\n");
            checks.append("if (Term").append(i).append(".read() != ").append(i + 1)
                    .append(") throw new AssertionError();\n");
        }
        var source = classes.resolve("Probe.java");
        Files.writeString(source, """
                package fixture;
                public class Probe {
                    public static void main(String[] args) {
                        %s
                        System.out.println("ready");
                    }
                }
                %s
                """.formatted(checks, types));
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-g", "-proc:none", "-d", classes.toString(), source.toString());
        if (status != 0) throw new IOException("Failed to compile the startup fixture");
    }

    private static void entry(ZipOutputStream zip, String name, Path file) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        Files.copy(file, zip);
        zip.closeEntry();
    }

    private static void prepare(Path dir, int count) throws IOException {
        var before = dir.resolve("original");
        var after = dir.resolve("patched");
        compile(before, count, 0);
        compile(after, count, 1);
        try (var app = new ZipOutputStream(Files.newOutputStream(dir.resolve("app.jar")));
             var patch = new ZipOutputStream(Files.newOutputStream(dir.resolve("patch.zip")))) {
            entry(app, "fixture/Probe.class", before.resolve("fixture/Probe.class"));
            for (int i = 0; i < count; i++) {
                String path = "fixture/Term" + i + ".class";
                entry(app, path, before.resolve(path));
                entry(patch, count == 1 ? "original.class" : "original/" + path, before.resolve(path));
                entry(patch, count == 1 ? "patched.class" : "patched/" + path, after.resolve(path));
            }
        }
    }

    private static ProcessBuilder command(Path dir, int count, String agent) {
        String java = ProcessHandle.current().info().command().orElseThrow();
        String mode = count == 1 ? "=" : "=batch=";
        var builder = new ProcessBuilder(java, "-Djava.awt.headless=true",
                "-javaagent:" + agent + mode + dir.resolve("patch.zip"),
                "-cp", dir.resolve("app.jar").toString(), "fixture.Probe");
        builder.environment().keySet().removeAll(List.of("DISPLAY", "WAYLAND_DISPLAY", "JAVA_TOOL_OPTIONS",
                "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH"));
        return builder.redirectError(ProcessBuilder.Redirect.INHERIT);
    }

    private static double measure(ProcessBuilder builder) throws IOException, InterruptedException {
        long start = System.nanoTime();
        var child = builder.start();
        try (var output = child.inputReader()) {
            String line = output.readLine();
            double millis = (System.nanoTime() - start) / 1e6;
            if (child.waitFor() != 0 || !"ready".equals(line) || output.readLine() != null) {
                throw new IllegalStateException("Unexpected result from " + builder.command());
            }
            return millis;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("Pass old.jar new.jar classes rounds seed");
        int count = Integer.parseInt(args[2]);
        int rounds = Integer.parseInt(args[3]);
        var random = new Random(Long.parseLong(args[4]));
        if (count <= 0 || rounds <= 0) throw new IllegalArgumentException("Expected positive counts");
        var dir = Files.createTempDirectory("jflux-startup");
        try {
            prepare(dir, count);
            var trials = List.of(command(dir, count, args[0]), command(dir, count, args[1]));
            double[] samples = new double[2];
            System.out.println("classes,round,before_ms,after_ms,delta_ms");
            for (int i = -5; i < rounds; i++) {
                int first = random.nextInt(2);
                samples[first] = measure(trials.get(first));
                samples[1 - first] = measure(trials.get(1 - first));
                if (i >= 0) System.out.printf(Locale.ROOT, "%d,%d,%.4f,%.4f,%.4f%n", count, i,
                        samples[0], samples[1], samples[1] - samples[0]);
            }
        } finally {
            try (var paths = Files.walk(dir)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
