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
import vendor.Ticket;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TicketBenchmark {
    private static final int SIZE = 4096;
    private final int[] inputs = new int[SIZE];
    private final int[] counts = new int[SIZE];
    private final boolean[] left = new boolean[SIZE];
    private int index;

    @Setup
    public void prepare() {
        var random = new SplittableRandom(25);
        int extra = Boolean.getBoolean("bench.original") ? 0 : 3;
        int[] boundaries = {Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE};
        for (int i = 0; i < SIZE; i++) {
            inputs[i] = i < boundaries.length ? boundaries[i] : random.nextInt();
            counts[i] = i < 4 ? i - 1 : random.nextInt(-2, 257);
            left[i] = inputs[i] < 0;
            int expected = (int) (Math.abs((long) inputs[i]) + extra);
            int selected = left[i] ? inputs[i] : counts[i];
            int n = Math.max(0, counts[i]);
            if (new Ticket(inputs[i]).value != expected || Ticket.sum(counts[i]) != n * (n - 1) / 2 + extra
                    || Ticket.choose(left[i], inputs[i], counts[i]) != (int) (Math.abs((long) selected) + extra)) {
                throw new AssertionError("Unexpected Ticket result at input " + i);
            }
        }
    }

    @Benchmark
    public int construct() {
        return new Ticket(inputs[index++ & (SIZE - 1)]).value;
    }

    @Benchmark
    public int choose() {
        int i = index++ & (SIZE - 1);
        return Ticket.choose(left[i], inputs[i], counts[i]);
    }

    @Benchmark
    public int sum() {
        return Ticket.sum(counts[index++ & (SIZE - 1)]);
    }
}
