package io.jflux.benchmarks;

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import vendor.Batch;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class BatchBenchmark {
    private static final int SIZE = 4096;
    private final int[] counts = new int[SIZE];
    private final int[] limits = new int[SIZE];
    private final boolean[] enabled = new boolean[SIZE];
    private int index;

    @Setup
    public void prepare() {
        boolean original = Boolean.getBoolean("bench.original");
        var random = new SplittableRandom(25);
        for (int i = 0; i < SIZE; i++) {
            counts[i] = random.nextInt(-1, 33);
            limits[i] = random.nextInt(-512, 4097);
            enabled[i] = random.nextInt(4) != 0;
            int expected = expected(counts[i], limits[i], enabled[i], original);
            if (Batch.run(counts[i], limits[i], enabled[i]) != expected) {
                throw new AssertionError("Unexpected batch result at input " + i);
            }
        }
    }

    private static int expected(int count, int limit, boolean active, boolean original) {
        if (!active || count <= 0 || (!original && (count == 1 || limit <= 0))) return 0;
        int n = Math.abs(limit) + (original ? 0 : 3);
        int sum = 0;
        for (int i = count - 1; i >= 0; i--) {
            if (i % 4 != 2) {
                int divisor = i - Math.floorMod(limit, 256);
                sum += divisor == 0 ? -i : n / divisor;
            }
        }
        return sum;
    }

    @Benchmark
    public int run() {
        int i = index++ & (SIZE - 1);
        return Batch.run(counts[i], limits[i], enabled[i]);
    }
}
