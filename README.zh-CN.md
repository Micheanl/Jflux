# JFlux

[English](README.md) · [使用指南](docs/usage.md) · [MIT 许可证](LICENSE)

用普通 Java 表达式修改已编译的类。补丁编译器基于 JDK 25 的 Class-File API。
生成的类不依赖 JFlux，也不需要 Rust 或本地动态库。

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

第一条规则把 `baseDamage(x) - 3` 改为 `(baseDamage(x) + 5) * 2 - 3`。
原调用只执行一次，其他调用方和同名的 `long` 重载保持原行为。

## 快速开始

把 `JAVA_HOME` 指向 JDK 25。Windows 使用 `gradlew.bat`。

```sh
./gradlew build
./gradlew :examples:run
./gradlew :examples:runAgent
```

后两条命令分别使用离线改写和启动代理。两者输出相同。

```text
attack(10) = 27, defend(10) = 23102, reward(12) = 11
```

对照[原始类](examples/src/main/java/vendor/Combat.java)和
[补丁模板](examples/src/main/java/io/jflux/examples/Bonus.java)即可看到修改范围。

## 直接改写第三方 JAR

用原来的 `@Patch` 模板。生成新 JAR 时保留主清单、启动入口和资源，原包保持不变。

```sh
cli=cli/build/libs/cli.jar
digest=$(java -jar "$cli" hash vendor.jar)
java -jar "$cli" apply vendor.jar Bonus.class fixed.jar --expect "$digest"
```

实际构建时固定已审查版本的哈希。已签名或带启动脚本前缀的 JAR 仅可扫描。
多版本 JAR 中有版本覆盖的类禁止单独改写。嵌套 JAR 按资源保留。

没有源码时，用普通 `static final` 常量模板自动查找候选位置。

```sh
java -jar "$cli" scan vendor.jar NewLimits.class > uses.txt
```

检查清单里自动生成的方法签名、行号和指令位置。把确认要改的行从 `?` 改为 `+`，
再执行下面的命令。清单会校验 JAR 和模板的哈希。仅凭同值或类名无法证明引用来源。

```sh
java -jar "$cli" apply vendor.jar NewLimits.class limits.jar --uses uses.txt
```

[完整 JAR 示例](docs/usage.md#patch-a-third-party-jar) · [无源码扫描](docs/usage.md#discover-callers-without-sources) · [Agent 启动实测](benchmarks/README.md#jar-agent-startup)

## 多参数和对象

支持全部八种基本类型、对象和数组。
参数类型和顺序与目标重载保持一致。表达式模板返回被修改的值的类型，
它可以和目标方法的返回类型不同。只包含 `when` 的模板方法返回 `void`。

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

第一条规则只调整小计，原方法最后加上的手续费不参与折算。
查看[目标类](examples/src/main/java/vendor/Types.java)和
[完整模板](examples/src/main/java/io/jflux/examples/Typed.java)。
运行 `./gradlew :examples:runTypes` 或 `./gradlew :examples:runTypesAgent`，
两者都应输出 `total = 8.0, label = JFlux!, adjusted = 20`。

## 写补丁

| 写法 | 作用 |
| --- | --- |
| `match(expr)` | 修改当前方法里一次表达式求值的结果 |
| `local(expr)` | 根据赋值表达式定位局部变量，无需写变量名或槽位 |
| `when(old, replacement)` | 替换分支或循环条件，支持短路判断 |
| `index()` | 匹配由 `iinc` 更新且不属于方法参数的 `int` 循环计数器 |

模板方法与目标方法同名。要访问实例时，在静态模板中把目标实例放在第一位。
只使用实例方法参数时可以直接写实例模板。静态目标使用不带实例参数的静态模板。
找不到匹配或出现歧义时，转换器会报告错误。

## 修改分支汇合后的值

默认把条件和各分支一起写进标记。运行时只求值被选中的分支，补丁对结果生效一次。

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

[原方法](examples/src/main/java/vendor/Joins.java)中的 `scale` 在选择后加三。
打补丁后，无论选中哪一边，都会先把选中的值翻倍，再加三。
也可以选择整数 `switch` 表达式。简单的 `if/else` 如果两侧都给同一个局部变量槽位赋值，
汇合后立即读取该槽位，就可以用 `local(flag ? a : b)` 匹配。

[完整模板](examples/src/main/java/io/jflux/examples/JoinPatch.java)还演示了
如何在调用参数解析失败时恢复。已经求值的引用、`long` 和 `double` 参数都能保留，
无需重新执行。即使 `new StringBuilder(...)` 的对象尚未初始化，
`buffer` 也能修补构造器实参。构造器只执行一次，自身抛出的异常仍向外传播。

```sh
./gradlew :examples:runJoins
./gradlew :examples:runJoinsAgent
```

## 外部跳入、循环结果和构造器

下面三条规则节选自 [EdgePatch](examples/src/main/java/io/jflux/examples/EdgePatch.java)，
目标是 [Edges](examples/src/main/java/vendor/Edges.java)。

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

- 在 `Math.abs(flag ? a : b)` 中，选择 `a` 的分支会跳过 `b` 的读取，
  直接进入共享调用，因此默认拒绝这种局部匹配。
  加上 `@Rule(incoming = true)` 后，所有到达该调用的普通分支都会给结果加一。
  这个选项不包括异常处理器入口。
- 当选区包含回跳时，在模板中复述局部变量和循环结构即可定位原始指令。
  原循环只执行一遍。`match(total) * 2` 在循环退出后将结果翻倍，零次迭代也适用。
- `@Rule("<init>")` 按参数类型选择构造器重载。
  也可以在模板类里直接写同参数的构造器，用 `when` 修改条件，
  或用 [`match(text).trim()`](docs/usage.md#editing-constructors) 修改传给字段的值。
  原有的 `super(...)` 或 `this(...)` 调用会保留，可以修改其实参。
  调用完成前不能访问当前实例或添加异常处理器。

```sh
./gradlew :examples:runEdges
./gradlew :examples:runEdgesAgent
```

## 静态块和字段初始化

在补丁类里直接写同名、同类型字段，并保留目标字段的 `static` 属性。
用 `match` 选中完整的初始化表达式，在普通 `static` 块里用 `when` 修改条件。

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

[原类](examples/src/main/java/vendor/Defaults.java) 中有两个字段都用 `Math.abs(-7)` 初始化。
这个[补丁](examples/src/main/java/io/jflux/examples/DefaultsPatch.java) 只把 `limit` 改成 10，
`otherLimit` 仍然是 7。静态块按新条件计算出 `capacity = 10`。
实例字段在原位置写入，后面的字段能读到处理后的值。通过 `this(...)` 委派时只初始化一次。

只写字段时，规则覆盖所有直接初始化实例的构造器。补丁类中如果声明了带参数的构造器，
则按构造器签名分别匹配。静态块中的算术表达式和异常处理可以用 [`@Rule("<clinit>")`](docs/usage.md#static-blocks-and-fields)。
编译期常量使用下面的批量改写方式。

```sh
./gradlew :examples:runDefaults :examples:runDefaultsAgent
```

织入耗时与 Agent 启动开销分开测量，详见[基准报告](benchmarks/README.md#weaving-and-agent-startup)。

## 同步修改已内联的常量

有原始源码时，只需要在独立的补丁类中写出常量的新值。

```java
@Patch(Limits.class)
final class NewLimits {
    static final int MAX = 12;
    static final String UNIT = "mi";
}
```

用 `--sources` 提供可信的原版源码目录。JFlux 先核对原始编译产物，再在内存中修改声明，
重新编译目录内的调用方。示例中的 `MAX * 2` 会从 14 变成 24，拼接字符串和
`switch` 的分支也会同步更新。目录以外的调用方保持原样。

只有类文件时，用 `@Inlined` 指定已核实的直接引用位置。

```java
@Inlined("client.Route#unit")
static final String UNIT = "mi";
```

常量引用和普通字面量可能生成完全相同的指令，不能仅凭值推断出处。
没有源码时，请用 `javap -p -s -c` 确认每个位置。重载可写成 `client.Route#limit()I`，
同一方法多处加载可用 `client.Route#choose@1` 指定第一个匹配项。

```sh
./gradlew build
bash scripts/constants.sh 25
```

[完整命令与适用范围](docs/usage.md#inlined-constants) · [常量示例](examples/src/constantpatch/java/io/jflux/examples) · [性能对照](benchmarks/README.md#compiler-and-agent-comparison)

## 在模板中添加异常处理

`try` 块从选中的表达式开始，用普通 Java 的 `catch` 提供回退值，
用 `finally` 执行清理。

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

[原方法](examples/src/main/java/vendor/Handlers.java)计算
`base + Integer.parseInt(text) * 2`。解析失败时，`catch` 返回的 `-7`
会代入原表达式继续计算，所以 `parse(20, "bad", audit)` 返回 `6`。
成功和失败时清理都只执行一次。模板新增的 `catch` 优先于原有的外层处理器。
[完整模板](examples/src/main/java/io/jflux/examples/HandlerPatch.java)
还演示了如何保护 `long` 局部变量的赋值及处理嵌套异常。

```sh
./gradlew :examples:runHandlers
./gradlew :examples:runHandlersAgent
```

## 循环和多条规则

也可以修改[原始类](examples/src/main/java/vendor/Flow.java)已有的循环和异常处理逻辑。
下面节选的 [FlowPatch](examples/src/main/java/io/jflux/examples/FlowPatch.java)
为循环增加上限，改变短路求值时机，并在 `score` 中修改两处不同的表达式。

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

一个模板方法可以写多条 `when`，最后可接一条 `return`。
用 `@Rule("score")` 让另一个模板方法指向同一重载的其他位置。
所有规则都匹配原始指令，改写范围重叠时会拒绝转换。

完整示例还修改了 `try` 中的计算和 `catch` 中的回退值。
当 `javac` 为多个退出路径复制 `finally` 代码时，可以用 `@Rule(all = true)`
让 `match` 或 `local` 覆盖所有副本。该选项也会修改同一方法中
`finally` 之外的所有匹配位置。

```sh
./gradlew :examples:runFlow
./gradlew :examples:runFlowAgent
```

## 模块

- [api](api) 定义注解和标记方法。
- [core](core) 规划并执行字节码修改。
- [cli](cli) 生成可独立运行的命令行工具。
- [agent](agent) 在类首次加载时应用预编译补丁。
- [examples](examples) 展示两种使用方式及兼容性检查。
- [benchmarks](benchmarks) 用 JMH 对比原版、手改源码、JFlux 和 Mixin。

## 目前的边界

这是实验性编译器。目标方法可以包含嵌套循环、switch 和异常处理器。
`match` 或 `local` 选中的表达式可以跨越异常保护区的起止位置。
原指令各自的保护范围保持不变，追加的运算沿用最后一条匹配指令的保护范围。
汇合时每条路径都要提供类型兼容的值。外部跳入需显式开启，且操作数栈必须兼容。
循环选区的跳转目标须位于选区内或指向选区出口。
转换失败时原始字节保持不变。详见[使用指南](docs/usage.md)。

编译器和 Agent 使用 JDK 25。持续集成在 Java 8、17、21、25 上运行离线改写后的示例，
同时覆盖保留和移除调试信息的类。请确认新增调用在目标 JVM 上可用。
兼容 Java 8 时建议用 `javac --release 8` 编译模板，拼接字符串可用 `concat`。
