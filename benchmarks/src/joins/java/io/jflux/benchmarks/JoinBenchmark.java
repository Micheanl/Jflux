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
import vendor.Choice;
import vendor.Recovery;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class JoinBenchmark {
    private static final int SIZE = 4096;
    private static final boolean ORIGINAL = Boolean.getBoolean("bench.original");
    private final long[] bases = new long[SIZE];
    private final boolean[] flags = new boolean[SIZE];
    private final int[] left = new int[SIZE];
    private final int[] right = new int[SIZE];
    private final int[] factors = new int[SIZE];
    private final int[] divisors = new int[SIZE];
    private int index;

    @Setup
    public void prepare() {
        var random = new SplittableRandom(25);
        for (int i = 0; i < SIZE; i++) {
            bases[i] = random.nextLong();
            flags[i] = random.nextBoolean();
            left[i] = random.nextInt();
            right[i] = random.nextInt();
            factors[i] = random.nextInt(1, 33);
            divisors[i] = i % 64 == 0 ? 0 : random.nextInt(1, 1025);

            int chosen = flags[i] ? left[i] : right[i];
            long unit = Math.abs((long) chosen) + (ORIGINAL ? 0 : 3);
            int expected = (int) (bases[i] + unit * factors[i]);
            int quotient = divisors[i] == 0 ? -1 : (int) ((long) chosen / divisors[i]);
            if (priceAt(i) != expected || recoverAt(i) != bases[i] + quotient) {
                throw new AssertionError("Unexpected join or recovery at input " + i);
            }
        }
        index = 0;
    }

    private int priceAt(int i) {
        return Choice.price((int) bases[i], flags[i], left[i], right[i], factors[i]);
    }

    private long recoverAt(int i) {
        if (!ORIGINAL) return Recovery.total(bases[i], flags[i], left[i], right[i], divisors[i]);
        try {
            return Recovery.total(bases[i], flags[i], left[i], right[i], divisors[i]);
        } catch (ArithmeticException error) {
            return bases[i] - 1;
        }
    }

    @Benchmark
    public int price() {
        return priceAt(index++ & (SIZE - 1));
    }

    @Benchmark
    public long recover() {
        return recoverAt(index++ & (SIZE - 1));
    }
}
