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

[Original class](examples/src/main/java/vendor/Combat.java) ·
[Patch template](examples/src/main/java/io/jflux/examples/Bonus.java) ·
[CLI and agent guide](docs/usage.md)

## How edits work

| Marker | What it selects |
| --- | --- |
| `match(expr)` | One occurrence of the compiled expression in the named method |
| `local(expr)` | One initializer immediately before an integer local store |
| `when(old, replacement)` | One forward comparison of the integer argument against a constant |

A template method uses the target method's name. Pass the receiver first in
a static template to reference the current instance. Use an instance template
when only the argument is needed. For static targets, use a static template
without a receiver. Missing or ambiguous matches stop the transformation.

## Project layout

| Module | Purpose |
| --- | --- |
| [api](api) | `@Patch` and the three compile-time markers |
| [core](core) | `Weaver.apply(originalBytes, templateBytes)` |
| [cli](cli) | Standalone `cli.jar` with `hash`, `apply` and `bundle` commands |
| [agent](agent) | Apply a prepared replacement at initial class definition |
| [examples](examples) | A small target, its patch and executable checks |
| [benchmarks](benchmarks) | Optional JMH comparison with hand-edited code and SpongePowered Mixin |

## Current scope

This is an experimental compiler. Targets take one `int` and return `int`.
Each method accepts one rule. Expression edits support straight-line code,
integer constants, addition, subtraction and multiplication. A condition can
change the operator or threshold of a single integer comparison. Loops,
exception handlers, switches and compound conditions are outside this subset.

The compiler and agent run on JDK 25. CI exercises offline output on Java 8,
17, 21 and 25 with and without debug metadata. These checks cover the sample
class. Test your actual library before distributing any changes.

[Contributing](CONTRIBUTING.md) · [MIT license](LICENSE)
