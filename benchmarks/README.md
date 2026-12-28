# JFlux benchmarks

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
