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
to the CLI.

## Patch a third-party JAR

Use the setup at the top of this page. This example makes an executable
JAR with the original class and a caller that checks the edited behavior.
For an existing library, compile your template with that library and
`api.jar` on the class path. Keep the original archive and pin its hash.

```bash
jar cfe "$out/input.jar" "$demo" -C "$classes" vendor/Combat.class \
    -C "$classes" io/jflux/examples/Demo.class
digest=$(java -jar "$cli" hash "$out/input.jar")
java -jar "$cli" apply "$out/input.jar" "$template" "$out/fixed.jar" \
    --expect "$digest"
java -Xverify:all -jar "$out/fixed.jar"
```

The template names the target with `@Patch`. The CLI accepts a JAR for
ordinary edits, `@Inlined` constants, reviewed scans and `--sources` rebuilds.
The JAR digest covers the entire input file. Output is staged next to the
destination and published under a new name. The CLI reads a private copy
of the pinned bytes. Keep enough temporary space for a copy of the input
and enough memory for the archive bytes and decompressed class files.

The manifest, main class, service files, resources and entry order stay
in place. Compression can change the physical ZIP representation.
Application classes under `BOOT-INF/classes` and `WEB-INF/classes` are
recognized. Nested JARs remain resources. Duplicate entries, ambiguous
class paths and damaged class data are rejected.

Signed JARs and archives with executable launcher prefixes are read-only.
An edit to a class with a version override in a multi-release JAR is
rejected to prevent different runtimes from silently running different
edits. Scans cover the base classes only. Inspect versioned callers and
external dependencies separately.

To run the original unsigned JAR with a prepared patch, use the batch
agent even for a one-class change.

```bash
java -jar "$cli" bundle "$out/input.jar" "$template" "$out/fix.zip" \
    --expect "$digest"
java -Xverify:all "-javaagent:$agent=batch=$out/fix.zip" -jar "$out/input.jar"
```

The [agent restrictions](#publish-the-classes-together) still apply.
Choose offline output when an executable JAR uses a custom class loader.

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
Use the [batch API](#inlined-constants) for `ConstantValue` fields.
See [InitializerTest](../core/src/test/java/io/jflux/core/InitializerTest.java)
for object and array allocation, conflicting rules and failure handling.

## Inlined constants

Use a separate `@Patch` class with just the new `static final` declarations.
JFlux reads their `ConstantValue` attributes without loading the template.
All eight primitive types and `String` are supported. Match the original
field names and types. A field initialized by a runtime call belongs to
[static blocks and fields](#static-blocks-and-fields).

A Java compiler resolves references to constant variables at compile time
([JLS §13.1](https://docs.oracle.com/javase/specs/jls/se25/html/jls-13.html#jls-13.1)).
For example, `return Limits.MAX;` and `return 7;` can generate identical
instructions. An expression such as `Limits.MAX * 2` can become just `14`.
Use the original sources when available. Never use a whole-program search
for the old literal as evidence that a load came from a particular field.

### Rebuild the source set

[NewLimits](../examples/src/constantpatch/java/io/jflux/examples/NewLimits.java)
changes the two declarations in [Limits](../examples/src/constants/java/vendor/Limits.java).

```java
@Patch(Limits.class)
final class NewLimits {
    static final int MAX = 12;
    static final String UNIT = "mi";
}
```

This standalone example builds a small input tree with JDK 25 and Bash.
In a real build, pin the class directory hash from a reviewed input.

```bash
./gradlew build
cli=cli/build/libs/cli.jar
agent=agent/build/libs/agent.jar
sources=examples/src/constants/java
patches=examples/src/constantpatch/java/io/jflux/examples
out=$(mktemp -d)
javac -proc:none -g -d "$out/classes" "$sources"/{client,vendor}/*.java
javac -proc:none -cp "api/build/libs/api.jar:$out/classes" \
    -d "$out/rules" "$patches"/*.java
javac -proc:none -cp "$out/classes" -d "$out/check" \
    examples/src/compatibility/java/io/jflux/examples/ConstantCheck.java
expected=$(java -jar "$cli" hash "$out/classes")
rule="$out/rules/io/jflux/examples/NewLimits.class"
java -jar "$cli" apply "$out/classes" "$rule" "$out/result" \
    --expect "$expected" --sources "$sources"
java -Xverify:all -cp "$out/check:$out/result" \
    io.jflux.examples.ConstantCheck patched source
```

Supply **trusted sources for the exact original version**. JFlux reads
UTF-8 Java files under the source directory, checks that the original
compilation reproduces every input class byte for byte, edits the specified
initializer expressions in memory and recompiles the full set. This
updates uses inside the owner, downstream constants, branches, switch keys,
annotations and folded expressions. The original files stay untouched.
Equal-valued references can produce identical bytes even from different
sources, so the byte check alone cannot establish provenance.

Use one self-contained source set with a common Java release and debug
profile. The compiler infers the release, standard debug modes and parameter
metadata. Only JDK classes and the supplied sources are available. Annotation
processing and implicit compilation are disabled. A missing class, mismatched
baseline, compilation error or change in the emitted class names aborts the
operation before publication. Callers outside this set remain unchanged.

### Discover callers without sources

The following example uses the setup from [Rebuild the source set](#rebuild-the-source-set).
It packages the original owner and the direct callers. The scanner needs
only their class files and the compiled `NewLimits` template.

```bash
jar cf "$out/routes.jar" -C "$out/classes" vendor/Limits.class \
    -C "$out/classes" client/Route.class
java -jar "$cli" scan "$out/routes.jar" "$rule" > "$out/uses.txt"
javap -p -s -c -cp "$out/routes.jar" client.Route vendor.Limits
```

The review file pins both input and template hashes. A row has the field
name, the exact selector, a class-level clue, the available source line
and a zero-based instruction number. A missing line or field-only
position is shown as `-1`. Scanning also works on class directories.

| Clue | Interpretation |
| --- | --- |
| `owner-reference` | The constant pool names the owner without a matching member reference or declared signature |
| `owner` | The use is inside the declaring class |
| `alias-reference` | The class refers to a possible copy of the constant in another class |
| `owner-member` | A field or method reference can explain the owner's class entry |
| `signature` | A field or method descriptor mentions the owner |
| `value-only` | Only the old value matches |
| `string-switch` | A hash dispatch makes editing an isolated switch literal unsafe |

**No clue proves provenance.** A unique load in a class mentioning the
owner can still be a literal. Code such as `LIMIT * 2` can leave the
owner's name while storing only the folded number. The scan cannot
recover that expression. Use trusted source when available, especially
for annotations, concatenations and folded values. A method dispatching
on a string hash gets `!` rows and requires source rebuilding.

Change the leading `?` to `+` on the verified rows. In the example,
select these four sites and keep the rest unchanged.

| Field | Selector |
| --- | --- |
| MAX | `vendor.Limits#current()I@1` |
| MAX | `client.Route#limit()I@1` |
| MAX | `client.Route#choose(Z)I@1` |
| UNIT | `client.Route#unit()Ljava/lang/String;@1` |

The second load in `choose` and the equal value in `other` must stay at
seven. Approve at least one site per edited field. The CLI rescans the
input and checks all selected rows. An untouched review, duplicate sites
or a stale input or template aborts before output is published.
Use `--uses` in place of `--expect` for this workflow.

```bash
java -jar "$cli" apply "$out/routes.jar" "$rule" "$out/routes-new.jar" \
    --uses "$out/uses.txt"
java -Xverify:all -cp "$out/check:$out/routes-new.jar" \
    io.jflux.examples.ConstantCheck patched binary
java -jar "$cli" bundle "$out/routes.jar" "$rule" "$out/routes.zip" \
    --uses "$out/uses.txt"
java -Xverify:all "-javaagent:$agent=batch=$out/routes.zip" \
    -cp "$out/check:$out/routes.jar" io.jflux.examples.ConstantCheck patched binary
```

The equivalent Java calls are `Constants.scan(classes, template)` and
`Constants.apply(classes, template, selected)`. Pass the selected subset of
the scan results for the same inputs. Store the digests yourself when
persisting API selections. Use `Weaver.applyAll(classes, template)` for a
regular template or a template with explicit `@Inlined` sites.

### Select direct uses in class files

When only binaries are available, inspect the callers with `javap -p -s -c`.
[BinaryLimits](../examples/src/constantpatch/java/io/jflux/examples/BinaryLimits.java)
names the uses in [Route](../examples/src/constants/java/client/Route.java)
and in the declaring class.

```java
@Patch(Limits.class)
final class BinaryLimits {
    @Inlined({"#current", "client.Route#limit()I", "client.Route#choose@1"})
    static final int MAX = 12;

    @Inlined("client.Route#unit")
    static final String UNIT = "mi";
}
```

| Selector | Effect |
| --- | --- |
| `#current` | Select a method in the constant owner |
| `client.Route#unit` | Select a unique method with a unique old literal |
| `client.Route#limit()I` | Select a specific JVM method descriptor |
| `client.Route#choose@1` | Select the first matching load in instruction order |
| `client.Other#ALIAS` | Update a static final copy of the same type and value |
| `client.Other#ALIAS:I` | Select an integer field even if a method has the same name |
| `client.Counter#add(I)I@inc1` | Select an encoded `iinc` operand |
| `client.Kind#id(I)I@case1` | Select an integer switch key |

Occurrences are one-based and counted separately for loads, increments
and switch keys that match the old value. Direct writes and returns to
known narrow integer types are checked for overflow. Switch key collisions
are rejected. A large increment expands to an equivalent integer addition.
Use binary names such as `app.Outer$Inner`. Every constant needs an explicit
site list. Include all direct uses, including reads of any alias. Missing,
ambiguous, stale and overlapping selections fail. A site is a claim by the
patch author about a particular load. JFlux cannot prove its origin, detect
an omitted use or infer folded expressions. Use the source path for those.
The source path follows source references and does not use the site lists.

The binary example deliberately includes only the two classes with direct
uses. Run it after the setup above.

```bash
mkdir -p "$out/direct/vendor"
cp "$out/classes/vendor/Limits.class" "$out/direct/vendor/"
cp -R "$out/classes/client" "$out/direct/"
javap -p -s -c -cp "$out/direct" client.Route
direct=$(java -jar "$cli" hash "$out/direct")
binary="$out/rules/io/jflux/examples/BinaryLimits.class"
java -jar "$cli" apply "$out/direct" "$binary" "$out/selected" \
    --expect "$direct"
java -Xverify:all -cp "$out/check:$out/selected" \
    io.jflux.examples.ConstantCheck patched binary
```

### Publish the classes together

Directory hashes cover the sorted class paths and the SHA-256 of each
class. The output directory contains all input classes, including unchanged
ones. Keep resources on the class path separately. Output paths must be new.
Use `bundle` with the same arguments to produce a ZIP of changed class pairs.

```bash
java -jar "$cli" bundle "$out/classes" "$rule" "$out/limits.zip" \
    --expect "$expected" --sources "$sources"
java -Xverify:all "-javaagent:$agent=batch=$out/limits.zip" \
    -cp "$out/check:$out/classes" io.jflux.examples.ConstantCheck patched source
```

Use the batch agent with ordinary unsigned classes loaded by the system
loader. Before registration it compares every changed class with the class
path and checks for already loaded classes, named modules and signed JAR
entries. If a check fails, the entire batch is skipped. The agent checks
each actual definition again. There is no rollback if a later transformer
or a class path change interferes during loading. For those environments,
deploy the offline output as one unit. The archive contains original code
and must come from a trusted source.

The Java API takes class bytes keyed by binary name. Both calls return a
complete map. Keep the input arrays immutable while using the result.

```java
var all = Constants.rebuild(classes, newLimitsBytes, sourceDirectory);
var selected = Constants.apply(directClasses, binaryLimitsBytes);
```

Run `bash scripts/constants.sh 25` and `bash scripts/jars.sh 25` to check both
paths and the executable archive after building.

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

A single-class archive contains exactly `original.class` and `patched.class`.
It includes the original bytecode. Treat both the archive and the compiler
inputs as trusted code. The agent checks incoming bytes against the original.
This check does not authenticate the replacement.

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
