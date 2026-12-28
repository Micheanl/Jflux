package io.jflux.benchmarks;

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import vendor.Division;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class DivisionBenchmark {
    private static final int SIZE = 4096;
    private static final boolean ORIGINAL = Boolean.getBoolean("bench.original");
    private final int[] numerators = new int[SIZE];
    private final int[] divisors = new int[SIZE];
    private final int[] mixed = new int[SIZE];
    private final int[] audit = new int[1];
    private int index;

    @Setup
    public void prepare() {
        var random = new SplittableRandom(25);
        for (int i = 0; i < SIZE; i++) {
            numerators[i] = random.nextInt();
            int divisor = random.nextInt(1, 1025);
            divisors[i] = random.nextBoolean() ? divisor : -divisor;
            mixed[i] = i % 64 == 0 ? 0 : divisors[i];
            verify(numerators[i], divisors[i]);
            verify(numerators[i], mixed[i]);
        }
        audit[0] = 0;
    }

    private void verify(int a, int b) {
        int before = audit[0];
        int expected = b == 0 ? -1 : (int) ((long) a / b);
        if (quotient(a, b) != expected || audit[0] != before + 1) {
            throw new AssertionError("Unexpected result or cleanup count for " + a + " / " + b);
        }
    }

    private int quotient(int a, int b) {
        if (!ORIGINAL) return Division.quotient(a, b, audit);
        try {
            return Division.quotient(a, b, audit);
        } catch (ArithmeticException error) {
            return -1;
        } finally {
            audit[0]++;
        }
    }

    @Benchmark
    public int normal() {
        int i = index++ & (SIZE - 1);
        return quotient(numerators[i], divisors[i]);
    }

    @Benchmark
    public int occasionalFailure() {
        int i = index++ & (SIZE - 1);
        return quotient(numerators[i], mixed[i]);
    }

    @TearDown(Level.Iteration)
    public void checkCleanup() {
        if (audit[0] != index) throw new AssertionError("Expected one cleanup per call");
    }
}
