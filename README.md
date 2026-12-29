# JFlux

[![CI](https://github.com/Micheanl/Jflux/actions/workflows/ci.yml/badge.svg)](https://github.com/Micheanl/Jflux/actions/workflows/ci.yml)
[![MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)
[简体中文](README.zh-CN.md)

Write a Java expression to change one call site, a local initializer or a branch.
JFlux compiles those edits into an existing class using the JDK 25 Class-File API.
The patched class has no runtime dependency on JFlux.

```java
import static io.jflux.api.Edit.*;
import io.jflux.api.Patch;
import vendor.Combat;

@Patch(Combat.class)
final class Bonus {
    static int attack(Combat self, int x) {
        return (match(self.baseDamage(x)) + 5) * 2;
    }

    static int defend(Combat self, int x) {
        return local(self.baseDamage(x) + 3) * 2;
    }

    void reward(int x) {
        when(x >= 10, x >= 15);
    }
}
```

The original `attack` returns `baseDamage(x) - 3`. The first rule produces
`(baseDamage(x) + 5) * 2 - 3`. The call still happens once. Other callers and
the `long` overload stay untouched.

## Try it

Set `JAVA_HOME` to a JDK 25 installation. Use `gradlew.bat` on Windows.

```sh
./gradlew build
./gradlew :examples:run
./gradlew :examples:runAgent
```

Both examples print `attack(10) = 27, defend(10) = 23102, reward(12) = 11`.
One runs a rewritten class. The other supplies the original class and a patch
archive to a startup agent. The build runs both as integration checks.

For a mixed-parameter example, run `./gradlew :examples:runTypes` or
`./gradlew :examples:runTypesAgent`. Both print
`total = 8.0, label = JFlux!, adjusted = 20`.

[Original class](examples/src/main/java/vendor/Combat.java) ·
[Patch template](examples/src/main/java/io/jflux/examples/Bonus.java) ·
[CLI and agent guide](docs/usage.md)

## Patch a third-party JAR

Use the same `@Patch` template. The new JAR keeps the manifest, entry point
and resources. The original archive stays untouched.

```sh
cli=cli/build/libs/cli.jar
digest=$(java -jar "$cli" hash vendor.jar)
java -jar "$cli" apply vendor.jar Bonus.class fixed.jar --expect "$digest"
```

Pin the reviewed input hash in a real build. Signed JARs and archives with
launcher prefixes are read-only. Version-overridden classes cannot be
edited individually. Nested JARs stay intact.

Without source, scan for possible uses of the constants in a template.

```sh
java -jar "$cli" scan vendor.jar NewLimits.class > uses.txt
```

Review the generated descriptors and locations. Change `?` to `+` only for
confirmed uses. The list pins both hashes. A matching value or class name
alone cannot prove that a literal came from the field.

```sh
java -jar "$cli" apply vendor.jar NewLimits.class limits.jar --uses uses.txt
```

[JAR example](docs/usage.md#patch-a-third-party-jar) · [Caller discovery](docs/usage.md#discover-callers-without-sources) · [Agent startup](benchmarks/README.md#jar-agent-startup)

## How edits work

| Marker | What it selects |
| --- | --- |
| `match(expr)` | One occurrence of the compiled expression in the named method |
| `local(expr)` | The value assigned to a local variable |
| `when(old, replacement)` | A branch or loop condition, including short-circuit tests |
| `index()` | A non-parameter `int` loop counter updated by `iinc` |

A template method uses the target method's name. Pass the receiver first in
a static template to reference the current instance. Use an instance template
when only the argument is needed. For static targets, use a static template
without a receiver. Missing or ambiguous matches stop the transformation.

## Multiple parameters and objects

The same markers work with all eight Java primitives, references and arrays.
Keep the parameter types and order of the original overload. The patch returns
the type of the edited value, even when the enclosing method returns a
different type. A template containing only `when` rules returns `void`.

```java
@Patch(Types.class)
final class Typed {
    static double total(Types self, long count, double price,
                        double rate, int fee) {
        return match(self.subtotal(count, price)) * rate;
    }

    static String label(String text, String suffix) {
        return local(text.trim()).concat(suffix);
    }

    static void accepts(int score, int minimum) {
        when(score >= minimum, score > minimum);
    }
}
```

The original adds the fee after calling `subtotal`. Only the subtotal is
scaled. See the [target](examples/src/main/java/vendor/Types.java) and the
[complete template](examples/src/main/java/io/jflux/examples/Typed.java).

## Editing a value where branches meet

By default, select the entire choice, including its condition. Only the
chosen arm runs. The edit applies once to its result.

```java
@Patch(Joins.class)
final class JoinPatch {
    static int abs(boolean left, int a, int b) {
        return match(Math.abs(left ? a : b)) + 1;
    }

    static long scale(boolean left, long a, long b) {
        return match(left ? a : b) * 2L;
    }

    static String pick(boolean first, boolean second,
                       String a, String b, String c) {
        return local(first ? a : second ? b : c).trim();
    }
}
```

In [Joins](examples/src/main/java/vendor/Joins.java), `scale` adds three
after the choice. Either path now doubles the selected value before that
addition. An integer `switch` expression can also be selected. For a simple
`if/else` that assigns both arms to the same slot and immediately reads it
at the join, use `local(flag ? a : b)`.

The [full template](examples/src/main/java/io/jflux/examples/JoinPatch.java)
also recovers a failed parse inside a call. Its pending reference, `long`
and `double` arguments survive recovery without being evaluated again.
In `buffer`, the edit handles the argument to `new StringBuilder(...)`
while the receiver is still uninitialized. The constructor runs once and
its own exceptions propagate.

```sh
./gradlew :examples:runJoins
./gradlew :examples:runJoinsAgent
```

## Shared entries, loop results and constructors

Three rules from [EdgePatch](examples/src/main/java/io/jflux/examples/EdgePatch.java)
target [Edges](examples/src/main/java/vendor/Edges.java).

```java
@Patch(Edges.class)
final class EdgePatch {
    @Rule(incoming = true)
    static int choose(boolean flag, int a, int b) {
        return match(Math.abs(b)) + 1;
    }

    static int sum(int n) {
        int total = 0;
        for (int i = 0; i < n; i++) total += i;
        return match(total) * 2;
    }

    @Rule("<init>")
    int init(int raw) {
        return match(Math.abs(raw)) + 3;
    }
}
```

- In `Math.abs(flag ? a : b)`, the left arm jumps straight to the shared
  call. JFlux rejects this partial selection by default. With
  `@Rule(incoming = true)`, every normal branch reaching that call gets
  the extra one. Exception handler entries remain excluded.
- Repeat the locals and loop structure in the template to match a region
  containing a back edge. The original loop runs once. `match(total) * 2`
  doubles the result at exit, including the zero-iteration case.
- `@Rule("<init>")` selects the constructor by parameter types. You can also
  use the template's own constructor with the same parameters to write
  `when` or [`match(text).trim()`](docs/usage.md#editing-constructors).
  JFlux preserves the target's `super(...)` or `this(...)` call.
  You can edit its arguments. Until that call completes, you cannot access
  the receiver or install a handler.

```sh
./gradlew :examples:runEdges
./gradlew :examples:runEdgesAgent
```

## Static blocks and fields

Write the field with the same name, type and `static` modifier as the target.
Wrap its full initializer in `match`. Use `when` inside a normal static block.

```java
@Patch(Defaults.class)
final class DefaultsPatch {
    static int limit = match(Math.abs(-7)) + 3;
    String label = match("  JFlux  ").trim();
    String title = match(Defaults.readLabel()).trim();

    static {
        when(limit > 8, limit > 10);
    }
}
```

Two fields in [Defaults](examples/src/main/java/vendor/Defaults.java)
start with `Math.abs(-7)`. [DefaultsPatch](examples/src/main/java/io/jflux/examples/DefaultsPatch.java)
changes only `limit` to 10. The new condition sets `capacity` to 10.
Instance fields keep their original write order, so later initializers
see the edited values even when construction goes through `this(...)`.

A field-only patch covers every directly initializing constructor. If the
patch declares parameterized constructors, each matches its own overload.
Use [`@Rule("<clinit>")`](docs/usage.md#static-blocks-and-fields) for arithmetic
or recovery in a static block. Use a separate [constant patch](#updating-inlined-constants)
for values compiled into callers.

```sh
./gradlew :examples:runDefaults :examples:runDefaultsAgent
```

See the [weaving and startup measurements](benchmarks/README.md#weaving-and-agent-startup).

## Updating inlined constants

With the original sources, declare just the new values in a separate patch.

```java
@Patch(Limits.class)
final class NewLimits {
    static final int MAX = 12;
    static final String UNIT = "mi";
}
```

Pass `--sources` to verify and recompile the trusted original source set.
This updates folded arithmetic, strings and switch keys. Callers outside
the set stay unchanged. For class files alone, mark reviewed direct uses.

```java
@Inlined("client.Route#unit")
static final String UNIT = "mi";
```

A constant reference and a literal can compile to identical instructions.
Inspect each site with `javap -p -s -c`. Use a descriptor for overloads
or a one-based occurrence such as `client.Route#choose@1` for repeated loads.

```sh
./gradlew build
bash scripts/constants.sh 25
```

[Commands and limits](docs/usage.md#inlined-constants) · [Examples](examples/src/constantpatch/java/io/jflux/examples) · [Performance](benchmarks/README.md#compiler-and-agent-comparison)

## Adding exception handlers

Start the `try` block with the selected expression. Use ordinary Java
`catch` and `finally` blocks to recover a value and run cleanup.

```java
@Patch(Handlers.class)
final class HandlerPatch {
    static int parse(int base, String text, int[] audit) {
        try {
            return match(Integer.parseInt(text)) + 1;
        } catch (NumberFormatException error) {
            return -7;
        } finally {
            audit[0]++;
        }
    }
}
```

The [original](examples/src/main/java/vendor/Handlers.java) computes
`base + Integer.parseInt(text) * 2`. A failed parse supplies `-7` to the
surrounding calculation, so `parse(20, "bad", audit)` returns `6`.
Cleanup runs once on either path. The template's catch runs before an
existing outer handler. The [full template](examples/src/main/java/io/jflux/examples/HandlerPatch.java)
also wraps a `long` initializer and handles a nested exception.

```sh
./gradlew :examples:runHandlers
./gradlew :examples:runHandlersAgent
```

## Loops and multiple rules

You can also edit expressions inside [existing loops and handlers](examples/src/main/java/vendor/Flow.java).
This excerpt from [FlowPatch](examples/src/main/java/io/jflux/examples/FlowPatch.java)
caps a loop, changes which calls are short-circuited and edits two distinct
expressions in `score`.

```java
@Patch(Flow.class)
final class FlowPatch {
    static void sum(int rounds, int cap) {
        when(index() < rounds, index() < rounds && index() < cap);
    }

    static int score(Flow self, int rounds, int price, int fee,
                     boolean open, boolean bypass) {
        when((open && self.eligible(rounds)) || bypass,
                !bypass && (open || self.eligible(rounds)));
        return match(Math.abs(price)) + 2;
    }

    @Rule("score")
    int adjustFee(int rounds, int price, int fee,
                  boolean open, boolean bypass) {
        return match(Math.max(fee, 0)) * 2;
    }
}
```

Put multiple `when` statements before an optional single `return`.
Use `@Rule("score")` on another template method to edit a separate site
in the same overload. Rules match the original instructions. Overlaps fail.

The full example also changes a calculation inside `try` and its fallback
inside `catch`. When `javac` copies a `finally` block to multiple exits,
`@Rule(all = true)` applies a `match` or `local` edit to every matching site.
It selects all matches in the method, including any outside `finally`.

```sh
./gradlew :examples:runFlow
./gradlew :examples:runFlowAgent
```

## Project layout

| Module | Purpose |
| --- | --- |
| [api](api) | `@Patch`, `@Rule` and compile-time markers |
| [core](core) | `Weaver.apply(originalBytes, templateBytes)` |
| [cli](cli) | Standalone `cli.jar` with `hash`, `apply` and `bundle` commands |
| [agent](agent) | Apply a prepared replacement at initial class definition |
| [examples](examples) | Targets, patch templates and executable checks |
| [benchmarks](benchmarks) | Optional JMH comparison with hand-edited code and SpongePowered Mixin |

## Current scope

JFlux is experimental. Targets can contain nested loops, switches and
exception handlers.
The expression selected by `match` or `local` may cross the start or end
of a protected region. Each original instruction keeps its own protection.
Appended operations inherit the protection of the final matched instruction.
Every selected path must supply a compatible value at the join.
External entries require explicit opt-in and compatible stack states.
Loop selections must keep their jumps within the selected region or reach
its exit. A rejected edit leaves the original bytes unchanged.
See the [usage guide](docs/usage.md) for the supported forms.

The compiler and agent run on JDK 25. CI exercises offline output on Java 8,
17, 21 and 25 with and without debug metadata. Test your actual library and
check that any added calls are available on your minimum Java version.

[Contributing](CONTRIBUTING.md) · [MIT license](LICENSE)
