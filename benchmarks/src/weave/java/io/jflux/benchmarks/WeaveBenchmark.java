package io.jflux.benchmarks;

import io.jflux.core.Weaver;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class WeaveBenchmark {
    public enum Target {
        Combat("Bonus", "Demo"),
        Edges("EdgePatch", "EdgeDemo"),
        Defaults("DefaultsPatch", "DefaultsDemo");

        final String rule;
        final String demo;

        Target(String rule, String demo) {
            this.rule = rule;
            this.demo = demo;
        }
    }

    @Param
    public Target target;
    private byte[] original;
    private byte[] patch;

    private static byte[] bytes(String name) throws ClassNotFoundException {
        try (var input = WeaveBenchmark.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            if (input == null) throw new ClassNotFoundException(name);
            return input.readAllBytes();
        } catch (IOException failure) {
            throw new ClassNotFoundException(name, failure);
        }
    }

    @Setup
    public void prepare() throws ReflectiveOperationException {
        String owner = "vendor." + target;
        original = bytes(owner);
        patch = bytes("io.jflux.examples." + target.rule);
        byte[] output = Weaver.apply(original, patch);
        var loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] data = name.equals(owner) ? output : bytes(name);
                return defineClass(name, data, 0, data.length);
            }
        };
        loader.loadClass("io.jflux.examples." + target.demo).getMethod("main", String[].class)
                .invoke(null, (Object) new String[0]);
    }

    @Benchmark
    public byte[] apply() {
        return Weaver.apply(original, patch);
    }
}
