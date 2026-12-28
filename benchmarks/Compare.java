import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class Compare {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static volatile byte[] output;

    record Input(String name, byte[] original, byte[] template, byte[] expected, int count) {
        static Input load(String name, String suffix, String rule, int count) throws Exception {
            var build = Path.of("examples/build");
            var files = build.resolve("classes/java/main");
            String resource = "vendor/" + name + ".class";
            return new Input(name, Files.readAllBytes(files.resolve(resource)),
                    Files.readAllBytes(files.resolve("io/jflux/examples/" + rule + ".class")),
                    Files.readAllBytes(build.resolve("patched" + suffix).resolve(resource)), count);
        }
    }

    record Compiler(String name, MethodHandle apply) {
        static Compiler load(String name, URLClassLoader loader) throws Exception {
            var type = Class.forName("io.jflux.core.Weaver", true, loader);
            var signature = MethodType.methodType(byte[].class, byte[].class, byte[].class);
            return new Compiler(name, MethodHandles.publicLookup().findStatic(type, "apply", signature));
        }

        void run(Input input, int round) throws Throwable {
            long allocated = THREAD.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < input.count; i++) {
                output = (byte[]) apply.invokeExact(input.original, input.template);
            }
            long elapsed = System.nanoTime() - start;
            allocated = THREAD.getCurrentThreadAllocatedBytes() - allocated;
            if (!Arrays.equals(input.expected, output)) throw new AssertionError(name + " " + input.name);
            if (round >= 0) System.out.printf(Locale.ROOT, "%s,%s,%d,%.3f,%.1f%n", name, input.name, round,
                    elapsed / (1000.0 * input.count), allocated / (double) input.count);
        }
    }

    private static URLClassLoader loader(String jar) throws Exception {
        return new URLClassLoader(new URL[]{Path.of(jar).toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 2) throw new IllegalArgumentException("Pass two standalone cli.jar paths");
        var inputs = new ArrayList<>(List.of(Input.load("Combat", "", "Bonus", 2600),
                Input.load("Edges", "Edges", "EdgePatch", 900),
                Input.load("Defaults", "Defaults", "DefaultsPatch", 1300)));
        try (var first = loader(args[0]); var second = loader(args[1])) {
            var variants = new ArrayList<>(List.of(Compiler.load("first", first), Compiler.load("second", second)));
            System.out.println("compiler,class,round,us_per_class,bytes_per_class");
            for (int round = -20; round < 16; round++) {
                for (var input : inputs) {
                    for (var variant : variants) variant.run(input, round);
                }
                Collections.reverse(variants);
                Collections.rotate(inputs, 1);
            }
        }
    }
}
