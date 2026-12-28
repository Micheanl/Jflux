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
import vendor.Combat;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class CombatBenchmark {
    private final Combat combat = new Combat(7);
    private final int[] inputs = new int[16384];
    private final int[] scores = new int[16384];
    private int index;

    @Setup
    public void prepare() {
        boolean original = Boolean.getBoolean("bench.original");
        int hit = original ? 10 : 33;
        int scaled = original ? 16 : 32;
        int combo = original ? 16 : 82;
        if (combat.attack(10) != hit || combat.defend(10) != ((scaled ^ 0x5a5a) - 2)
                || combat.reward(12) != (original ? 13 : 11)
                || combat.combo(10) != ((combo ^ 0x5a5a) - 1) || combat.calls != 4) {
            throw new AssertionError("Benchmark fork loaded unexpected class bytes");
        }
        var random = new SplittableRandom(25);
        for (int i = 0; i < inputs.length; i++) {
            inputs[i] = random.nextInt();
            scores[i] = random.nextInt(-16, 41);
        }
    }

    @Benchmark
    public int combo() {
        return combat.combo(inputs[index++ & (inputs.length - 1)]);
    }

    @Benchmark
    public int attack() {
        return combat.attack(inputs[index++ & (inputs.length - 1)]);
    }

    @Benchmark
    public int defend() {
        return combat.defend(inputs[index++ & (inputs.length - 1)]);
    }

    @Benchmark
    public int reward() {
        return combat.reward(scores[index++ & (scores.length - 1)]);
    }
}
