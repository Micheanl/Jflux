# JFlux benchmarks

## JAR agent startup

The largest fixture reached its first verified result **9.6% sooner**
with the new agent. Smaller fixtures did not show a repeatable gain.
The earlier agent is from
[`8054750`](https://github.com/Micheanl/Jflux/commit/8054750f5402784f546f307ea9d613af88102acf).
The benchmark used OpenJDK 25.0.2 on Linux x86-64, Ryzen 9 7945HX.

[BatchStartup.java](BatchStartup.java) builds an unsigned application
JAR and a replacement ZIP. Each observation starts a fresh JVM and
executes every patched class. The timer starts immediately before process
creation and stops when the child prints `ready` after checking every
result. The driver also requires a successful exit. Fixture compilation
and ZIP creation happen before timing. One class uses the original
single-class protocol. Larger sets use the batch agent.

Each size used two runs of 60 pairs, each after five warmup pairs, with
randomized order within each pair. Times below are in milliseconds.
The last column gives the median of the 120 paired differences and a 95%
bootstrap interval from 3,000 resamples. Negative values favor the update.

| Classes | Old median | New median | Old p95 | New p95 | Paired change [95% CI] |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 49.45 | 49.23 | 57.16 | 57.47 | −0.19 [−0.91, +0.99] |
| 2 | 54.49 | 53.82 | 63.39 | 63.83 | +1.02 [−0.32, +1.91] |
| 64 | 75.59 | 75.64 | 90.17 | 90.56 | −1.33 [−2.72, +0.22] |
| 256 | 119.37 | 107.96 | 139.02 | 130.34 | −12.43 [−13.99, −9.08] |

For 256 classes the two median comparisons were 119.57 → 106.02 and
119.37 → 109.72 ms. The new agent won 99 of 120 pairs. An early trial
suggested an improvement for 64 classes that the larger study could
not confirm. The results describe short processes loading many small
classes from one local JAR, with files already in the OS cache.

During profiling, class path preflight took about 15.5 ms on the
64-class fixture. The agent now indexes module packages once, reads
small ZIP entries into sized buffers and reuses a local JAR handle
when consecutive resolved resources identify the same JAR and version.
Every target still gets a class path lookup, original byte check and
signature check. The agent JAR grew from 8,657 to 11,065 bytes.

To repeat, build `:agent:jar` at the baseline in a separate checkout,
set `before` to its absolute JAR path, then run the following in the
new checkout. Adjust the CPU list to match the host.

```bash
./gradlew :agent:jar
javac -proc:none -d benchmarks/build/startup benchmarks/BatchStartup.java
for seed in 25 26; do
    for count in 1 2 64 256; do
        taskset -c 24,26 java -Djava.awt.headless=true \
            -cp benchmarks/build/startup BatchStartup \
            "$before" agent/build/libs/agent.jar "$count" 60 "$seed" \
            > "benchmarks/build/startup/$seed-$count.csv"
    done
done
```

## Compiler and agent comparison

Measurements below compare the constant-support revision with
[`a18c6f8`](https://github.com/Micheanl/Jflux/commit/a18c6f8f3d53ec843a6e1237ada40bb13b957254)
on OpenJDK 25.0.2, Ryzen 9 7945HX, Linux x86-64. Timings vary with
JIT compilation, host load and storage. The older revision has no batch
constant API.

### Alternating compiler builds

[Compare.java](Compare.java) loads two standalone CLI JARs in separate
class loaders. It alternates their order and rotates the examples. Each
JVM performs 20 warmup rounds and 16 measured rounds. Each round runs
2,600 transforms of Combat, 900 of Edges and 1,300 of Defaults per build.
The last output of each batch must match the expected class byte for byte.
Every transform includes verification. The benchmark also records bytes
allocated on the calling thread.

Build the old revision separately and set `before` to its standalone
`cli/build/libs/cli.jar`. From the checkout under test, run both orders.

```bash
./gradlew build
after=cli/build/libs/cli.jar
javac -proc:none -d benchmarks/build/compare benchmarks/Compare.java
compare=(taskset -c 12,14 java -Djava.awt.headless=true -Xms256m -Xmx256m
    -cp benchmarks/build/compare Compare)
"${compare[@]}" "$before" "$after" > benchmarks/build/forward.csv
"${compare[@]}" "$after" "$before" > benchmarks/build/reverse.csv
```

Times are medians of 32 batches in µs/class. The last column counts
paired rounds where the new compiler took less time.

| Class | Before | After | Less time | KiB before | KiB after | Wins |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Combat | 29.128 | 25.932 | 11.0% | 90.60 | 80.82 | 31/32 |
| Edges | 83.242 | 65.907 | 20.8% | 219.48 | 178.33 | 31/32 |
| Defaults | 63.704 | 47.252 | 25.8% | 210.65 | 143.45 | 32/32 |

Across the two JVMs the new medians ranged from 25.15 to 26.98 µs for
Combat, 64.66 to 67.28 µs for Edges and 46.45 to 48.49 µs for Defaults.
The respective old ranges were 28.64–31.43, 77.81–85.70 and 63.38–66.79.
An earlier pair of runs during development measured reductions of 13.3%,
16.3% and 25.7%. The table uses the final clean build.

The compiler now compares method signatures without repeatedly expanding
descriptors and skips debug records in templates. It uses a simpler
transform for a single unguarded edit. For a straight-line constructor
starting with a no-argument superclass call, the compiler can establish
receiver initialization without generating a temporary stack map.
Other constructors still use frame analysis. All seven previous example
outputs were byte-identical across builds.

### Agent registration and process startup

The single-class path passes the archive name directly to `ZipFile`.
Both builds check the archive and class names before registering a
transformer. The table shows two runs with the Defaults fixture pinned
to CPUs 24 and 26. Each run shuffled the two builds in each round,
discarded five warmup pairs and measured 60 pairs of fresh JVMs.
For registration only, temporary benchmark builds recorded
`System.nanoTime()` at entry to `premain` and immediately after registration.
Separate uninstrumented builds timed process creation to the first
verified result. No timing code ships in the agent.

| Mode | Build | Median 1 | Median 2 | p95 1 | p95 2 |
| --- | --- | ---: | ---: | ---: | ---: |
| Registration, µs | Before | 1003 | 973 | 1147 | 1044 |
| Registration, µs | After | 879 | 843 | 1173 | 935 |
| Process to ready, ms | Before | 48.54 | 48.69 | 54.23 | 54.32 |
| Process to ready, ms | After | 48.19 | 48.87 | 55.78 | 54.43 |

Registration medians fell 12.4% and 13.4%. The whole-process paired
median changes were −0.51 and +0.41 ms. Both 95% bootstrap intervals
included zero. There is no clear end-to-end speedup on this workload.
The [startup driver](#time-to-the-first-verified-result) accepts the
previous agent JAR as its third argument for process-level comparisons.

### Updating inlined constants

The [constant examples](../docs/usage.md#inlined-constants) were timed with
fresh JVMs on CPUs 24 and 26, JDK 25 classes with full debug information,
warm files and default verification. The inputs and hashes were prepared
outside the timer. Each CLI observation runs `apply` to a new output
directory, including JVM startup and I/O. The binary example selects
direct sites in two classes. The source example reproduces and rebuilds
three classes, including derived expressions and a switch. They do
different work. Every output was executed and checked.

| Operation | Median 1, ms | Median 2, ms | p95 1 | p95 2 |
| --- | ---: | ---: | ---: | ---: |
| CLI, explicit binary sites | 108.4 | 120.1 | 114.7 | 147.5 |
| CLI, source rebuild | 484.0 | 516.1 | 528.0 | 571.8 |
| Three classes, offline | 40.6 | 39.7 | 69.3 | 51.6 |
| Three classes, batch agent | 68.2 | 67.6 | 89.6 | 77.4 |
| Paired batch agent increment | 26.8 | 26.5 | 44.0 | 40.9 |

Each CLI run used two warmups and ten timed observations per mode.
For the last three rows, each run used five warmups and 30 measured
pairs of `ConstantCheck patched source` processes. Timing ran from process
creation to successful exit, including the check. The agent received
a prebuilt ZIP. Neither approach does a source rebuild at class load time.

## Weaving and agent startup

The measurements in this section are from the earlier initializer
release, `a18c6f8`. See the [paired comparison](#compiler-and-agent-comparison)
for the subsequent compiler changes.

These measurements cover different operations. The compiler transforms
class bytes and verifies the result. The startup agent reads a prepared
archive, checks the original bytes and returns the replacement at class
definition. An application using the offline output can skip the agent.

### Weaving time

```sh
./gradlew :benchmarks:measureWeave
./gradlew :benchmarks:measureWeave -PweaveTargets=Combat,Edges
```

[WeaveBenchmark](src/weave/java/io/jflux/benchmarks/WeaveBenchmark.java)
preloads the target and template bytes, transforms a sample and runs its
demo in an isolated loader before timing. Each operation calls `Weaver.apply`
on the same original bytes. It includes parsing, matching, rewriting and
verification. JVM startup, file I/O and ZIP creation are outside the timer.

The full configuration uses JMH 1.37, one thread, two forks, 20 warmup
iterations and five measured iterations of 500 ms each. Shorter warmups
left `Edges` compiling during measurement. Use `-Pquick=true` for a smoke
test. Save `benchmarks/build/reports/jmh/weave.json` between runs.

Two runs on Linux x86-64, Ryzen 9 7945HX, OpenJDK 25.0.2, using
`taskset -c 12,14 ./gradlew --offline --no-daemon :benchmarks:measureWeave`.
The baseline used the same benchmark harness with compiler revision
[`7061e7f`](https://github.com/Micheanl/Jflux/commit/7061e7ff7d44cbc4d40b53563d5948ebaacc3e7d)
and `-PweaveTargets=Combat,Edges`. Both pairs of input class files were
byte-identical across revisions. The older compiler rejects `Defaults`.

Each score is the JMH mean in microseconds per class. The range spans
the four fork means. Allocation is the mean of both runs in KiB per class.

| Class | Compiler | Run 1 | Run 2 | Fork range | KiB/class |
| --- | --- | ---: | ---: | ---: | ---: |
| Combat | 7061e7f | 27.644 | 26.710 | 26.449–28.428 | 87.6 |
| Combat | Current | 28.700 | 27.319 | 26.867–30.053 | 87.4 |
| Edges | 7061e7f | 78.719 | 84.516 | 78.579–88.791 | 219.3 |
| Edges | Current | 83.117 | 142.511 | 79.799–191.422 | 221.4 |
| Defaults | Current | 61.402 | 63.090 | 58.677–65.791 | 208.9 |

The two `Combat` means were 3.1% higher on average with overlapping
fork ranges. One current `Edges` fork kept speeding up from 244.768
to 156.819 µs during measurement. Its samples are included above.
For a separate comparison we doubled warmup to 20 seconds per JVM.

```sh
./gradlew :benchmarks:measureWeave -PweaveTargets=Edges -PweaveWarmup=40
```

| Edges, longer warmup | Mean µs/class | JMH error | Fork 1 | Fork 2 |
| --- | ---: | ---: | ---: | ---: |
| 7061e7f | 81.759 | ±2.312 | 81.707 | 81.810 |
| Current | 84.240 | ±9.348 | 80.188 | 88.293 |

The longer run averaged 3.0% higher on the current compiler. The two
current forks fell on opposite sides of the baseline, so these data do
not establish a repeatable difference. All six existing example classes
and the agent JAR remained byte-identical across revisions.

On the older compiler a separate JFR profile of `Edges` attributed
about 27% of 352 in-weaver execution samples to class verification and
17% to stack frame analysis. Both checks remain enabled. These numbers
describe warm, repeated transforms of small classes on this machine.

### Time to the first verified result

```sh
./gradlew :agent:jar :examples:patchEdges :examples:bundleEdges \
    :examples:patchDefaults :examples:bundleDefaults
java -Djava.awt.headless=true -cp examples/build/classes/java/main \
    benchmarks/Startup.java Defaults 40
java -Djava.awt.headless=true -cp examples/build/classes/java/main \
    benchmarks/Startup.java Edges 40
```

[Startup.java](Startup.java) launches a new JVM for each observation.
The parent times process creation through receipt of a ready line after
the child has checked the class behavior. The child must exit successfully.
Compilation of the driver and preparation of the archive are outside the
timer. An optional third argument supplies a different agent JAR.

The driver shuffles five modes in each round using a fixed seed. Blank
prints the ready line, original uses unmodified classes, offline loads
the patched output directly, empty agent adds a no-op premain to offline,
and JFlux loads the original classes with the prepared archive.
The last three modes check the same result.

Two runs on the same system used `taskset -c 24,26` before each Java
command, five warmup rounds, then 40 measured rounds per mode. All
figures are milliseconds. Differences are computed within each round
before taking the median or 95th percentile.

| Defaults | Median 1 | Median 2 | p95 1 | p95 2 |
| --- | ---: | ---: | ---: | ---: |
| Blank | 26.338 | 24.079 | 31.297 | 26.817 |
| Original | 25.972 | 24.769 | 32.188 | 27.422 |
| Offline | 26.047 | 24.689 | 33.744 | 26.826 |
| Empty agent | 49.331 | 46.238 | 57.160 | 53.930 |
| JFlux agent | 52.948 | 47.227 | 58.708 | 53.400 |
| JFlux agent minus offline | 24.260 | 23.325 | 32.572 | 29.398 |
| Empty agent minus offline | 22.760 | 21.200 | 26.997 | 27.191 |
| JFlux agent minus empty agent | 2.765 | 1.186 | 9.458 | 9.661 |

For `Edges`, the paired median increment over offline was 22.911 and
24.310 ms at `7061e7f`, then 24.190 and 22.784 ms on this revision.
The agent JAR and patched `Edges` class were byte-identical. Most of
the observed startup increment was also present with an empty agent.
The difference from that control includes archive handling, class loading
and class path differences. These small, warm-filesystem examples cannot
predict cold startup or the cost of loading a larger application.

## Shared calls, constructors and loop back edges

```sh
./gradlew :benchmarks:compareEdges
```

[TicketRules](src/tickets/java/io/jflux/benchmarks/TicketRules.java)
adds three to the absolute value assigned to a final field in `Ticket(int)`.
The second rule includes both incoming branches to a shared `Math.abs`
call. The third selects a complete counting loop and adds three to the
result once, after the loop. Compare with the
[hand edit](src/manual/java/vendor/Ticket.java). The
[original](src/tickets/java/vendor/Ticket.java) omits all three additions.

Each fork checks 4,096 seeded inputs, including integer overflow and loops
with zero iterations. The loop oracle uses the arithmetic series formula.
`construct` reads the field of a new, non-escaping ticket, so the JVM may
eliminate the allocation. `sum` uses counts from −2 to 256.

The full run uses three forks per method, one worker thread, four warmup
iterations and five measurement iterations of 200 ms each. Results go to
`benchmarks/build/reports/jmh/edges/{original,manual,jflux}.json`.
Use `-Pquick=true` for a smoke test.

### Edge measurements

Two runs on OpenJDK 25.0.2, Linux x86-64, Ryzen 9 7945HX, using
`taskset -c 8,10 ./gradlew --no-daemon :benchmarks:compareEdges`.
Times are JMH means in ns/op. The range covers the six fork means in
each row. Measured allocation stayed below 0.001 B/op.

| Method | Variant | Run 1 | Run 2 | Fork range |
| --- | --- | ---: | ---: | ---: |
| choose | Original | 1.129 | 1.144 | 1.018–1.304 |
| choose | Hand edit | 1.307 | 1.038 | 1.019–1.355 |
| choose | JFlux | 1.049 | 1.085 | 1.017–1.187 |
| construct | Original | 0.600 | 0.599 | 0.595–0.608 |
| construct | Hand edit | 0.851 | 0.739 | 0.647–0.953 |
| construct | JFlux | 0.641 | 0.604 | 0.598–0.683 |
| sum | Original | 18.550 | 19.293 | 18.254–20.423 |
| sum | Hand edit | 23.901 | 20.823 | 20.574–24.498 |
| sum | JFlux | 23.938 | 21.581 | 20.477–24.210 |

All three patched methods had the same `javap -p -s -c` instructions as
the hand edits. With `-g:none` and targets 8, 17, 21 and 25, the class
files differed in the loop exit stack map. JFlux retained the unused
counter slot where javac dropped it. The loop took 0.2% and 3.6% longer
than the hand edit in the two runs, with overlapping fork ranges. These
samples do not establish a fixed overhead. The measurements exclude
transformation time, agent startup and exception recovery on incoming paths.

## Branch joins and stack recovery

```sh
./gradlew :benchmarks:compareJoins
```

[ChoiceRules](src/choices/java/io/jflux/benchmarks/ChoiceRules.java) adds three
after the two branches reach their shared `Math.abs` call. The caller still
multiplies the result and adds the base. The original skips the extra three.
Compare `price` with the [hand edit](src/manual/java/vendor/Choice.java).

[RecoveryRules](src/choices/java/io/jflux/benchmarks/RecoveryRules.java)
guards the selected quotient in `base + (flag ? a : b) / divisor`.
One divisor in 64 is zero. A handler supplies `-1` and the pending `long`
base must be preserved. The [hand edit](src/manual/java/vendor/Recovery.java)
uses a temporary for the quotient. The original benchmark caller handles the
exception and returns `base - 1`.

Each fork checks 4,096 seeded inputs before timing `price` and `recover`.
The full run uses three forks per method, one worker, four warmup and five
measurement iterations of 200 ms each. JSON results are in
`benchmarks/build/reports/jmh/joins/{original,manual,jflux}.json`.
Use `-Pquick=true` for a smoke test.

### Join measurements

Two runs on OpenJDK 25.0.2, Linux x86-64, Ryzen 9 7945HX, using
`taskset -c 8,10 ./gradlew --no-daemon :benchmarks:compareJoins`.
Times are JMH means in ns/op. The range covers the six fork means in each
row. Allocation stayed below 0.001 B/op after warmup.

| Method | Variant | Run 1 | Run 2 | Fork range |
| --- | --- | ---: | ---: | ---: |
| price | Original | 1.648 | 1.855 | 1.495–1.973 |
| price | Hand edit | 1.700 | 1.540 | 1.504–1.731 |
| price | JFlux | 1.847 | 1.521 | 1.505–2.068 |
| recover | Caller catches | 1.659 | 1.897 | 1.627–1.970 |
| recover | Hand edit | 1.619 | 1.718 | 1.608–1.780 |
| recover | JFlux | 1.684 | 1.655 | 1.646–1.720 |

For `price`, JFlux emitted the same instructions as the hand edit.
For `recover`, it saved the already evaluated base in a local before the
guarded expression. The relative timing of the patched and hand-edited
implementations changed between runs. The measurements do not establish a
consistent speed difference or cover cold exceptions and transformation time.

## Adding exception handlers in a patch

```sh
./gradlew :benchmarks:compareHandlers
```

[DivisionRules](src/divisions/java/io/jflux/benchmarks/DivisionRules.java)
wraps a division in `try`, returns `-1` on division by zero and increments
an audit counter in `finally`. The [original](src/divisions/java/vendor/Division.java)
uses the same fallback and cleanup in the benchmark caller. Both the
[hand edit](src/manual/java/vendor/Division.java) and JFlux run the handlers
inside the target method.

The normal case uses only nonzero divisors. The occasional-failure case
uses the same inputs with every 64th divisor replaced by zero. Each fork
checks all 4,096 inputs in both modes, including the audit increment.
Every iteration also checks that the number of cleanups equals the number
of calls.

The full run uses three forks per method, one thread, four warmup iterations
and five measurement iterations of 200 ms each. Results are written to
`benchmarks/build/reports/jmh/handlers/{original,manual,jflux}.json`.
Use `-Pquick=true` for a smoke test. The exception cost depends on the JVM's
optimizations for repeatedly thrown exceptions.

### Handler measurements

Two runs on OpenJDK 25.0.2, Linux x86-64, Ryzen 9 7945HX, using
`taskset -c 8,10 ./gradlew --no-daemon :benchmarks:compareHandlers`.
Each score is a JMH mean in ns/op. The range covers six fork means across
both runs. All variants measured below 0.001 B/op after warmup.

| Input | Implementation | Run 1 | Run 2 | Fork range |
| --- | --- | ---: | ---: | ---: |
| Normal | Caller catches | 1.203 | 1.210 | 1.186–1.238 |
| Normal | Hand edit | 1.286 | 1.179 | 1.174–1.399 |
| Normal | JFlux | 1.208 | 1.217 | 1.186–1.246 |
| Every 64th fails | Caller catches | 1.188 | 1.182 | 1.172–1.192 |
| Every 64th fails | Hand edit | 1.199 | 1.236 | 1.185–1.269 |
| Every 64th fails | JFlux | 1.193 | 1.183 | 1.175–1.219 |

For this whole-return example, the generated instructions and exception
table match the hand edit. The timings vary between forks. They do not
measure cold exceptions, transformation time or every possible placement.
An expression inside a larger calculation can need additional local
stores and loads, and crossing multiple ranges with `finally` can add
cleanup paths to preserve the original exception routing.

## Loops, short-circuit guards and exception handlers

Run from the project root with JDK 25. Add `-Pquick=true` for a smoke test.

```sh
./gradlew :benchmarks:compareFlow
```

[BatchRules](src/batches/java/io/jflux/benchmarks/BatchRules.java) applies
two edits to [Batch.run](src/batches/java/vendor/Batch.java). The first
changes a short-circuit guard. The second adds three to a numerator inside
a protected loop body. Some iterations skip the division via `continue`.
A zero divisor takes the exception handler.

Each fork checks all 4,096 seeded inputs against an independent calculation
that explicitly tests for zero and sums in reverse order. The timed method
reads the next input and calls `run` once. Compare JFlux against the
[hand edit](src/manual/java/vendor/Batch.java) because the changed guard
affects how much work the loop executes. Exception costs may vary as the
JVM warms up.

The full run uses one thread, three forks per variant, four warmup iterations
and five measurement iterations of 300 ms each. Results are in
`benchmarks/build/reports/jmh/flow/{original,manual,jflux}.json`.
To inspect the generated branches and exception ranges without timing,
run `./gradlew :benchmarks:patchFlow :benchmarks:compileManualJava` and compare
the `javap -c` output for `vendor/Batch.class` under
`benchmarks/build/patchedFlow/` and `benchmarks/build/classes/java/manual/`.

### Local control-flow measurements

Two full runs of `taskset -c 8,10 ./gradlew --no-daemon :benchmarks:compareFlow`
on OpenJDK 25.0.2, Linux x86-64, Ryzen 9 7945HX. Times are JMH means
in ns/op. The range spans six individual fork means.

| Implementation | Run 1 | Run 2 | Fork range | Bytes/op |
| --- | ---: | ---: | ---: | ---: |
| Original | 10.483 | 10.596 | 10.214–11.117 | <0.001 |
| Hand edit | 9.287 | 9.559 | 9.239–10.023 | <0.001 |
| JFlux | 9.332 | 9.686 | 9.217–9.827 | <0.001 |

The two equivalent implementations have identical instructions and exception
ranges after resolving constant pool indices. The timing differences fall
within the observed variation. This measures warmed-up calls only.

## Multiple arguments and reference types

Run from the project root with JDK 25. Add `-Pquick=true` for a smoke test.

```sh
./gradlew :benchmarks:compareTypes
```

[Pricing](src/quotes/java/io/jflux/benchmarks/Pricing.java) changes two methods
in [Quote](src/quotes/java/vendor/Quote.java). The numeric case adds the third
argument to a product of a `long` and a `double`. The string case trims a label
before taking a substring. Half the input labels have surrounding spaces.
Each fork checks 4,096 seeded inputs before timing either method.

Compare the JFlux result against the [hand edit](src/manual/java/vendor/Quote.java)
for each method. The original performs different work. Timing includes array
access and input selection. Allocation includes objects created by the edits.
Results are in `benchmarks/build/reports/jmh/types/` under `original.json`,
`manual.json` and `jflux.json`. The full run uses three forks per method, one
thread, four warmup and five measurement iterations of 250 ms each.

To compare instructions from the two equivalent implementations, run the
same check as CI. It ignores constant pool indices and keeps the symbolic
names printed by `javap`.

```bash
./gradlew :examples:patch :examples:patchDefaults \
    :benchmarks:patchTypes :benchmarks:patchFlow \
    :benchmarks:patchHandlers :benchmarks:patchJoins :benchmarks:patchEdges \
    :benchmarks:compileManualJava
bash scripts/verify-bytecode.sh
```

### Local measurements

Two full runs on OpenJDK 25.0.2, Ryzen 9 7945HX, Linux x86-64,
with `taskset -c 8,10 ./gradlew --no-daemon :benchmarks:compareTypes`.
Each score is the JMH mean in ns/op across 15 measurement iterations.
The range covers the six individual fork means across both runs.

| Method | Variant | Run 1 | Run 2 | Fork range | Bytes/op |
| --- | --- | ---: | ---: | ---: | ---: |
| total | Original | 1.095 | 1.065 | 1.053–1.135 | <0.001 |
| total | Hand edit | 1.137 | 1.143 | 1.125–1.153 | <0.001 |
| total | JFlux | 1.138 | 1.127 | 1.126–1.155 | <0.001 |
| label | Original | 6.758 | 6.214 | 6.063–7.090 | 50.387 |
| label | Hand edit | 10.901 | 10.513 | 10.364–11.844 | 76.801 |
| label | JFlux | 10.677 | 10.726 | 10.588–10.937 | 76.801 |

Trimming the string adds work and allocation compared with the original.
JFlux emitted the same instructions as the hand edits. Differences in the
timings between those equivalent versions fell within run-to-run variation.
These measurements cover warm calls only.

## Original integer suite with Mixin

Run from the repository root with JDK 25. A quick run checks that all four
implementations compile, load and pass the fixture assertions.

```sh
./gradlew :benchmarks:compare -Pquick=true
```

For measurements, omit `-Pquick=true`. The full run uses three fresh forks per
method, one worker thread, four warmup iterations and five measurement iterations
of 300 ms each. JMH 1.37 writes JSON and allocation metrics to
`benchmarks/build/reports/jmh/`. Each run replaces the previous reports.

| Report | Class under test |
| --- | --- |
| `original.json` | Unchanged class from the examples module |
| `manual.json` | Equivalent changes applied directly to the source |
| `jflux.json` | Class produced by `:examples:patch` |
| `mixin.json` | Class transformed by SpongePowered Mixin 0.8.7 |

The Mixin task uses a standalone service and ASM 9.9. It performs a redirect,
a local variable update and a threshold change. The local variable injector
expects slot 2 and the fixture's debug information. All transformation takes
place before the benchmark starts. The Mixin and JMH dependencies belong to
optional source sets and are isolated from the JFlux runtime.

Compare patched variants against `manual`. Each fork checks the expected values
and side effects before measuring. The original class implements different
behavior and provides context for the cost of the unmodified operation.
Scores include reading the next precomputed input. They do not measure JVM
startup, transformation time or application throughput.
