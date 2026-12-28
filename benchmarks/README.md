# JFlux benchmarks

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
./gradlew :examples:patch :benchmarks:patchTypes :benchmarks:patchFlow \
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
