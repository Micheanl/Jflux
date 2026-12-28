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

## 写补丁

| 写法 | 作用 |
| --- | --- |
| `match(expr)` | 修改当前方法里一次表达式求值的结果 |
| `local(expr)` | 根据赋值表达式定位整型局部变量，无需写变量名或槽位 |
| `when(old, replacement)` | 替换一次整数比较的运算符或阈值 |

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

这是实验性编译器。目标方法限定为单个 `int` 参数并返回 `int`，每个方法一条规则。
表达式改写限于直线代码和整数加减乘。条件规则支持一次简单整数比较。
暂不支持循环、异常处理器、switch 和复合布尔逻辑。

编译器和 Agent 使用 JDK 25。持续集成在 Java 8、17、21、25 上运行离线改写后的示例，
同时覆盖保留和移除调试信息的类。实际库仍需独立验证。
