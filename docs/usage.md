# Applying a patch

Build with JDK 25 from the repository root. The examples below use Bash and
write to a new temporary directory. They keep the original class intact.

```bash
./gradlew build
cli=cli/build/libs/cli.jar
agent=agent/build/libs/agent.jar
classes=examples/build/classes/java/main
target="$classes/vendor/Combat.class"
template="$classes/io/jflux/examples/Bonus.class"
demo=io.jflux.examples.Demo
out=$(mktemp -d)
mkdir -p "$out/vendor"
expected=$(java -jar "$cli" hash "$target")
```

For a real project, record the digest of the reviewed input once and pin it in
your build. Computing a new digest from an unknown input on every run defeats
the version check. The CLI refuses to overwrite existing output files.

## Write a standalone class

```bash
java -jar "$cli" apply "$target" "$template" "$out/vendor/Combat.class" \
    --expect "$expected"
java -Xverify:all -cp "$out:$classes" "$demo"
```

The output directory precedes the original classes on the class path. Keep
the package path intact. For a different target, compile the template against
`api/build/libs/api.jar` and the target library, then provide both class files
to the CLI. The compiler operates on individual class files.

## Choosing a type and an overload

Match the target parameter list in declaration order. Parameter names and
local variable names do not participate in matching. A static template
may put the target instance first. If a real static overload accepts the
same arguments including that instance, JFlux rejects the ambiguity.

Write the marker first in the edited expression. You can use other
parameters after it, as in `match(units * price) + adjustment`.
Edits must leave a value of the original type. Java promotes small integers
during arithmetic, so write `(byte) (match(x) + 1)` for a byte result.
Use `!match(flag)` to invert a boolean value. Use `when(flag, !flag)`
to reverse a branch. Reference comparisons use identity, including null
checks. Generic types follow the erased JVM descriptors.

Keep calls and fields used in the replacement accessible from the target
class. A successful bytecode verification cannot guarantee that a library
or JDK method exists on another JVM. Compile the template against the
minimum runtime API, e.g. with `javac --release 8` for Java 8.
On Java 8 use `String.concat` with non-null strings. JFlux rejects
`invokedynamic` string concatenation when targeting pre-Java 9 class files.
Templates cannot introduce dependencies on their own helper classes.

## Patching control flow

Keep the original loops, handlers and switch statements in the target.
Use one or more `when` statements followed by an optional expression edit.
For example, [BatchRules](../benchmarks/src/batches/java/io/jflux/benchmarks/BatchRules.java)
changes a guard and a calculation inside the protected loop body.

```java
static int run(int count, int limit, boolean enabled) {
    when(enabled && count > 0, enabled && count >= 2 && limit > 0);
    return match(Math.abs(limit)) + 3;
}
```

Write the complete guard in evaluation order. JFlux matches the compiled
comparisons and jump destinations. Reordering equivalent predicates can
change which calls run. `&&`, `||` and `!` preserve Java's short-circuit
behavior. Use `index()` in the original pattern to bind a local integer
updated by `iinc` inside a backward jump. Reuse it in that rule's
replacement. Multiple identical loop guards are ambiguous.

Use `@Rule("run")` to give a second template method a different Java name.
Every rule matches the same original method. Edits are checked for overlap
and then applied in instruction order. No caller has to pick a priority.

When an expression is the last operation protected by a `try`, its added
instructions are emitted before the end of the protected range. The same
handlers therefore cover the edit. A rule may also target code in an
existing `catch` or `finally`. To patch duplicated cleanup, use
`@Rule(all = true)` on a separate `match` or `local` rule. This requires
at least one match and includes all identical sites in that overload.
It does not filter by source-level block. See the [full example](../examples/src/main/java/io/jflux/examples/FlowPatch.java).

## Apply a prepared archive at JVM startup

```bash
java -jar "$cli" bundle "$target" "$template" "$out/patch.zip" --expect "$expected"
java -Xverify:all "-javaagent:$agent=$out/patch.zip" -cp "$classes" "$demo"
```

The archive contains exactly `original.class` and `patched.class`. It includes
the original bytecode. Treat both the archive and the compiler inputs as trusted
code. The agent checks that the incoming bytes match the original. This check
does not authenticate the replacement.

The agent handles the first definition by the system class loader in an
unnamed module with an identifiable unsigned code source. It skips changed
classes, signed code, custom loaders and named modules. It does not support
live reload.

## Embed the compiler

Put `api.jar` and `core.jar` on the tool's class path. The standalone CLI JAR
also contains these classes. The Java API leaves input version checks to you.

```java
byte[] result = io.jflux.core.Weaver.apply(originalBytes, templateBytes);
```

A rejected rule throws an exception. The compiler returns a new byte array
only after checking all rules and verifying the result.
