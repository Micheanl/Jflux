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
import vendor.Quote;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class QuoteBenchmark {
    private static final int SIZE = 4096;
    private final long[] units = new long[SIZE];
    private final double[] prices = new double[SIZE];
    private final double[] adjustments = new double[SIZE];
    private final String[] labels = new String[SIZE];
    private final int[] ends = new int[SIZE];
    private int index;

    @Setup
    public void prepare() {
        var random = new SplittableRandom(25);
        boolean original = Boolean.getBoolean("bench.original");
        for (int i = 0; i < SIZE; i++) {
            units[i] = random.nextLong(1L << 34);
            prices[i] = random.nextDouble(100.0);
            adjustments[i] = random.nextDouble(-20.0, 20.0);
            String plain = Long.toHexString(random.nextLong());
            labels[i] = (i & 1) == 0 ? plain : " " + plain + " ";
            ends[i] = random.nextInt(1, plain.length() + 1);

            double product = units[i] * prices[i];
            double expected = (original ? product : product + adjustments[i]) - 1.0;
            String prefix = (original ? labels[i] : plain).substring(0, ends[i]);
            if (Quote.total(units[i], prices[i], adjustments[i]) != expected
                    || !prefix.equals(Quote.label(labels[i], ends[i]))) {
                throw new AssertionError("Unexpected Quote result at input " + i);
            }
        }
    }

    @Benchmark
    public double total() {
        int i = index++ & (SIZE - 1);
        return Quote.total(units[i], prices[i], adjustments[i]);
    }

    @Benchmark
    public String label() {
        int i = index++ & (SIZE - 1);
        return Quote.label(labels[i], ends[i]);
    }
}
