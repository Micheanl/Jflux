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

## Selecting a value across branches

Put the complete choice inside the existing marker. For the target
`Math.abs(left ? a : b)`, these rules have different effects.

| Expression | Effect |
| --- | --- |
| `match(Math.abs(left ? a : b)) + 1` | Add one after the shared call |
| `match(left ? a : b) + 1` | Add one before the shared call |
| `match(b) + 1` | Add one only on the right arm |
| `match(Math.abs(b)) + 1` | Rejected by default because another path reaches the call |

The matcher compares jumps, operand slots, switch keys and target
positions. Each path must produce exactly one compatible value. An edit
at a join runs once for each evaluation of the selected expression. A
different path that jumps directly to the same continuation skips the edit.

Use `local(left ? a : b)` for a conditional initializer. Without a handler
this also recognizes a simple `if/else` whose arms store to the same local
and immediately read it at the join. The two stores keep their positions.
See [JoinPatch](../examples/src/main/java/io/jflux/examples/JoinPatch.java)
and the [integer switch tests](../core/src/test/java/io/jflux/core/SwitchJoinTest.java).

### Including other branches

Use `@Rule(incoming = true)` when the edit should also apply to paths
entering the middle of the selection. In the example above the left arm
skips the load of `b` and jumps straight to `Math.abs`.

```java
@Rule(incoming = true)
static int choose(boolean left, int a, int b) {
    return match(Math.abs(b)) + 1;
}
```

Both arms now add one after the call. For `int x = left ? a : b`,
`local(b) * 3` with the same option triples the value reaching the shared
store. A shared reference store needs a compatible stack map type. If the
store sits on a protection boundary, select the entire initializer instead.
This option applies to `match` and `local`. It does not redirect exception
handlers or allow other branches to enter a rewritten `when` condition.

With a guarded expression, a branch entering after the initial save
preserves its own pending operands. An exception raised before that
branch enters the selection still goes to the original handlers.
See [IncomingTest](../core/src/test/java/io/jflux/core/IncomingTest.java).

### Selecting a loop

Write the target loop up to the selected result. The template describes
the existing instructions, including the jumps back to the loop header.

```java
static int sum(int n) {
    int total = 0;
    for (int i = 0; i < n; i++) total += i;
    return match(total) * 2;
}
```

The original loop runs in place. The multiplication runs once on exit,
even when the loop executes zero iterations. Nested loops, `break` and
`continue` can match when their destinations stay in the selection or
reach its single exit. The local slots, increments and branch targets must
match the compiled target. Keep new loops out of the replacement after
the marker. See [BackEdgeTest](../core/src/test/java/io/jflux/core/BackEdgeTest.java).

## Editing constructors

Select an overload by its parameter types. Use a value-returning template
method for arithmetic, exception recovery or a second edit on the same
constructor. Its result replaces just the marked value.

```java
@Rule("<init>")
int init(int raw) {
    return match(Math.abs(raw)) + 3;
}
```

For a condition or method-call expression, you can write a constructor
directly in the patch class. For example, this edits the value in
`this.text = text` in a target named `Label`.

```java
@Patch(Label.class)
final class Trim {
    Trim(String text) {
        match(text).trim();
    }
}
```

You can put `@Rule(incoming = true)` or `@Rule(all = true)` directly on
the template constructor for a `match` or `local` edit.
Leave the implicit `Object()` call in the template. JFlux preserves the
target's `super(...)` or `this(...)` and its field assignments. You can
edit delegation arguments, but cannot access the receiver or install a
handler until delegation completes.
See [ConstructorTest](../core/src/test/java/io/jflux/core/ConstructorTest.java)
and [EdgePatch](../examples/src/main/java/io/jflux/examples/EdgePatch.java).

## Static blocks and fields

The [Defaults example](../examples/src/main/java/io/jflux/examples/DefaultsPatch.java)
shows how to combine field declarations with a static block in one template.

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

A field declaration selects the original expression immediately before
the write to that exact field. Match the owner, name, type and storage
kind. You can omit `final` in the patch. The target's modifiers stay intact.
Literals are allowed here because the field identifies the destination.
A second field with the same expression keeps its original value.

If the template has only a no-argument constructor, JFlux looks for
instance field edits in **every** constructor that initializes the receiver
directly. Constructors delegating through `this(...)` inherit the edit.
This also applies to a field assignment written inside that sole no-argument
constructor, since the compiled instructions can be identical.

If the template declares parameterized constructors, each constructor's
edits apply only to the matching target signature. To combine class-wide
field edits with a single constructor edit, leave the default constructor
implicit and use a separate `@Rule("<init>")` method. Missing matches,
ambiguous writes and overlapping edits fail the entire patch.

A matching write can also come from an explicit assignment in an initializer.
The field's name, descriptor, receiver and expression must match. There is
no dependence on line numbers or a local variable table. For an explicitly
initialized null reference, use `match(null)` to match a plain null load.

Java compiles static field initializers and static blocks into one
`<clinit>` method. A direct static block can use `when`, a value-returning
call such as `match(text.stripLeading()).trim();`, or an assignment to
a field declared in the template. For example, the following statements
select the same field write as the first rule above.

```java
static int limit;
static {
    limit = match(Math.abs(-7)) + 3;
}
```

Use a static method without parameters for arithmetic or recovery.
The following rule recovers a failed `Integer.parseInt("bad")` call.

```java
@Rule("<clinit>")
static int read() {
    try {
        return match(Integer.parseInt("bad"));
    } catch (NumberFormatException ignored) {
        return 42;
    }
}
```

Only the selected computation changes. The template's initializer never
runs during weaving. An uncaught failure still occurs when the JVM initializes
the target. A class must already have the required initialization code.
JFlux rejects `ConstantValue` fields and leaves compiled callers unchanged.
See [InitializerTest](../core/src/test/java/io/jflux/core/InitializerTest.java)
for object and array allocation, conflicting rules and failure handling.

## Adding a handler to a selected expression

Start a template's `try` with a single `match` or `local` expression.
Use familiar Java returns, multi-catch, rethrows and cleanup. For example,
given a target that computes `base + Integer.parseInt(text) * 2`, the
following template edits just the parsing step.

```java
static int parse(int base, String text, int[] audit) {
    try {
        return match(Integer.parseInt(text)) + 1;
    } catch (NumberFormatException failure) {
        return -7;
    } finally {
        audit[0]++;
    }
}
```

Each return supplies the **selected value**. The caller's multiplication
and addition still run after recovery. With a base of 20, an input of
`"4"` yields 30 and `"bad"` yields 6. The counter advances once per call.
Values computed before the selected expression are preserved even when
the JVM clears the operand stack on entry to a handler.

JFlux copies the compiled handler code into the target. It remaps scratch
locals, branches and handler entries. The template's handlers get first
chance to catch an exception. An exception that escapes them still reaches
the surrounding handlers. Use only fields, classes and methods accessible
to the target at runtime. An explicit receiver such as `self` is useful
for updating an instance in `finally`.

### Crossing protected ranges

An expression may span multiple exception table ranges. The original
instructions and their protection boundaries stay in place. If an exception
escapes cleanup, the same exception object returns to the handlers of the
instruction that failed. New exceptions raised by appended code, recovery
or cleanup use the protection at the last matched instruction.

### Recovering pending values

For a guarded edit, JFlux derives the pending operand types from stack
frames in a temporary copy of the method. It saves the live values to
fresh locals and restores them in order after a successful edit or
recovery. Earlier calls and array updates are never replayed.

For `new StringBuilder(Integer.parseInt(left ? a : b))`, a handler around
the parse can supply a fallback capacity. The original allocation and its
duplicate references survive until the existing constructor call. If the
handler rethrows, that constructor never runs. The allocation and invocation
stay paired.

Each entry must have compatible operands and each normal exit must supply
one result. JFlux rejects unknown stack states and `when` edits moving
conditions across protection boundaries.
A handler template must protect the entire selection. Keep loops, switches,
parameter assignments, extra markers and lambdas out of the handler body.
Use a separate `@Rule` for another edit.

See [HandlerPatch](../examples/src/main/java/io/jflux/examples/HandlerPatch.java)
for the executable examples and [ProtectionTest](../core/src/test/java/io/jflux/core/ProtectionTest.java)
for class files with different handlers covering parts of one expression.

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
