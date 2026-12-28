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

## 多参数和对象

三种标记沿用原来的写法。支持全部八种基本类型、对象和数组。
参数类型和顺序与目标重载保持一致。表达式模板返回被修改的值的类型，
它可以和目标方法的返回类型不同。条件模板返回 `void`。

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
| `when(old, replacement)` | 替换一次数值比较、引用或布尔判断 |

模板方法与目标方法同名。要访问实例时，在静态模板中把目标实例放在第一位。
只使用实例方法参数时可以直接写实例模板。静态目标使用不带实例参数的静态模板。
找不到匹配或出现歧义时，转换器会报告错误。

## 模块

- [api](api) 定义注解和标记方法。
- [core](core) 规划并执行字节码修改。
- [cli](cli) 生成可独立运行的命令行工具。
- [agent](agent) 在类首次加载时应用预编译补丁。
- [examples](examples) 展示两种使用方式及兼容性检查。
- [benchmarks](benchmarks) 用 JMH 对比原版、手改源码、JFlux 和 Mixin。

## 目前的边界

这是实验性编译器。每个重载限一条规则。表达式改写要求直线代码，并保留原表达式类型。
条件支持一次数值比较、引用相等判断、空值检查或布尔参数判断。
暂不支持循环、异常处理器、switch 和复合布尔逻辑。

编译器和 Agent 使用 JDK 25。持续集成在 Java 8、17、21、25 上运行离线改写后的示例，
同时覆盖保留和移除调试信息的类。请确认新增调用在目标 JVM 上可用。
兼容 Java 8 时建议用 `javac --release 8` 编译模板，拼接字符串可用 `concat`。
