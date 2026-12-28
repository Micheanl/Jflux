import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import vendor.Defaults;
import vendor.Edges;

public final class Startup {
    public static final class EmptyAgent {
        public static void premain(String args) {}
    }

    public static final class Probe {
        public static void main(String[] args) {
            boolean patched = Boolean.parseBoolean(args[1]);
            if (args[0].equals("Edges")) {
                var item = new Edges(-7, -4);
                if (item.value != (patched ? 10 : 7) || item.offset != 4 || item.parentCalls != 1
                        || item.fieldCalls != 1 || Edges.sum(5) != (patched ? 20 : 10)
                        || Edges.choose(true, -5, 8) != (patched ? 6 : 5)) throw new AssertionError();
            } else if (args[0].equals("Defaults")) {
                var item = new Defaults();
                int expected = patched ? 10 : 7;
                if (Defaults.limit != expected || Defaults.capacity != expected || Defaults.otherLimit != 7
                        || Defaults.blockCalls != 1 || Defaults.reads != 1
                        || !item.label.equals(patched ? "JFlux" : "  JFlux  ")
                        || !item.title.equals(patched ? "Defaults" : "  Defaults  ")) throw new AssertionError();
            }
            System.out.println("ready");
        }
    }

    private static Path probeJar() throws IOException {
        var file = Files.createTempFile("probe", ".jar");
        file.toFile().deleteOnExit();
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", EmptyAgent.class.getName());
        try (var jar = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            for (var type : List.of(Probe.class, EmptyAgent.class)) {
                String name = type.getName() + ".class";
                jar.putNextEntry(new JarEntry(name));
                try (var bytes = type.getResourceAsStream(name)) {
                    bytes.transferTo(jar);
                }
            }
        }
        return file;
    }

    private record Trial(String name, ProcessBuilder builder, long[] samples) {
        void run(int index) throws IOException, InterruptedException {
            long start = System.nanoTime();
            var process = builder.start();
            try (var output = process.inputReader()) {
                String result = output.readLine();
                long elapsed = System.nanoTime() - start;
                if (process.waitFor() != 0 || !"ready".equals(result) || output.readLine() != null) {
                    throw new IllegalStateException("Unexpected result for " + name + ": " + result);
                }
                if (index >= 0) samples[index] = elapsed;
            }
        }

        void compare(Trial baseline) {
            var difference = new long[samples.length];
            Arrays.setAll(difference, i -> samples[i] - baseline.samples[i]);
            report(name + " minus " + baseline.name, difference);
        }
    }

    private static void report(String name, long[] values) {
        var sorted = values.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        double median = (sorted[(n - 1) / 2] + sorted[n / 2]) / 2e6;
        double p95 = sorted[(int) Math.ceil(n * 0.95) - 1] / 1e6;
        System.out.printf(Locale.ROOT, "%-26s %9.3f %9.3f%n", name, median, p95);
    }

    private static Trial trial(String name, int count, String target, Path probe, boolean offline, Path agent) {
        String classes = "examples/build/classes/java/main";
        if (offline) classes = "examples/build/patched" + target + File.pathSeparator + classes;
        var builder = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "-Djava.awt.headless=true");
        if (agent != null) builder.command().add("-javaagent:" + agent + "=examples/build/patch" + target + ".zip");
        builder.command().addAll(List.of("-cp", probe + File.pathSeparator + classes, Probe.class.getName(),
                target, Boolean.toString(offline || agent != null)));
        builder.environment().keySet().removeAll(List.of("DISPLAY", "WAYLAND_DISPLAY", "JAVA_TOOL_OPTIONS",
                "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
        return new Trial(name, builder.redirectError(ProcessBuilder.Redirect.INHERIT), new long[count]);
    }

    public static void main(String[] args) throws Exception {
        String target = args.length > 0 ? args[0] : "Defaults";
        int count = args.length > 1 ? Integer.parseInt(args[1]) : 30;
        if (!List.of("Edges", "Defaults").contains(target) || count < 1 || args.length > 3) {
            throw new IllegalArgumentException("Usage: Startup.java [Defaults|Edges] [rounds] [agent.jar]");
        }
        var agent = Path.of(args.length > 2 ? args[2] : "agent/build/libs/agent.jar");
        var probe = probeJar();
        var blank = trial("blank", count, "blank", probe, false, null);
        var original = trial("original", count, target, probe, false, null);
        var offline = trial("offline", count, target, probe, true, null);
        var noop = trial("empty agent", count, target, probe, true, probe);
        var patched = trial("agent", count, target, probe, false, agent);
        var trials = List.of(blank, original, offline, noop, patched);
        var order = new ArrayList<>(trials);
        var random = new Random(25);
        for (int i = -5; i < count; i++) {
            Collections.shuffle(order, random);
            for (var trial : order) trial.run(i);
        }
        System.out.printf("%s, %d rounds, process start to ready (ms)%n", target, count);
        System.out.printf("%-26s %9s %9s%n", "Mode", "median", "p95");
        for (var trial : trials) report(trial.name, trial.samples);
        patched.compare(offline);
        noop.compare(offline);
        patched.compare(noop);
    }
}
