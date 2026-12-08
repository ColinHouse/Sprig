# 发布状态

当前发布的 SDK 是 [v0.9.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.9.0-beta.1)。

| 项目 | 当前状态 |
|---|---|
| SDK / 编译器 | `0.9.0-beta.1` |
| 语言版本 | `0.8-dev`，尚未冻结 |
| 运行环境 | JDK 21+；SDK 不附带 JDK |
| VS Code 插件 | Marketplace 上的 `ColinHouse.sprig-language`，版本 `0.3.1`；需单独安装 SDK |
| 许可证 | Apache-2.0 |
| 平台 | Linux 和 macOS 为发布支持平台；Windows 是实验性预览 |

这是实验性 Beta，适合试用和反馈问题，还不建议迁移生产项目。安装发布的 SDK 即可学习当前教程，无需先从源码构建；见[安装说明](/guide/getting-started)和[插件说明](/guide/editor)。

## 这个版本新增了什么

以下变化相对于 v0.8.0-beta.1，已包含在 v0.9.0-beta.1 SDK 中：

- Gradle 和 Fabric：每个项目生成的类有自己的包 `sprig.user.<项目名>`，Gradle 构建还会带上项目自己的一份运行时，所以两个 Sprig 模组可以装进同一个游戏。
- 编译器：在函数的循环里用 `text += part` 拼长文本，耗时和文本长度成正比。用到已弃用的 Java API 会给出 `SPR-JVM-DEPRECATED` 警告，`sprig api` 会报告 `deprecated` 和 `forRemoval`。Java 调用相关的报错带 `example` 链接，指向新的 [Java 互操作实用配方](/guide/java-interop-cookbook)。
- 库：sprig-sqlite 的 `sqlite.transaction` 和 `transaction_run`，以及读写 CSV 表格的新库 [sprig-csv](https://github.com/ColinHouse/Sprig/tree/main/libraries/sprig-csv)。
- 工具：`sprig build --emit-java-only --with-runtime`，`sprig project` 会打印生成的包名。

完整变化和限制见 [v0.9.0-beta.1 发布说明（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.9.0-beta.1.md)。安装版本的具体功能以 `sprig capabilities --json` 为准。

## 从 v0.8.0 升级

Linux/macOS 的托管安装运行 `sprig upgrade`；手动解压的 SDK（包括 Windows）需要下载并校验新 ZIP。升级后在项目中运行 `sprig resolve`，更新记录编译器身份的锁文件。

Sprig 源码不用改。这次 MINOR 升级要改的是 Gradle 项目（包括 Fabric 模组）里的 Java 代码：

- 引用生成类的地方要加上项目的包名：`sprig.user.$M_main` 改成 `sprig.user.<项目名>.$M_main`。`javac` 会指出每一处，`./gradlew sprigInfo` 会打印包名，见 [Gradle 集成](/guide/gradle#在-java-里用-sprig-写的类)。
- Gradle 插件和编译器要来自同一个 SDK。按模板从 `SPRIG_HOME/libraries/sprig-gradle` 引入插件的项目不用管。
- 工具输出上的变化见发布说明的[升级部分（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.9.0-beta.1.md#upgrade-from-v080-beta1)。

## 网站、源码和发布版

网站随 `main` 分支维护，所以教程里会用到几项还没发布的功能，下面的列表逐项写明了。`sprig version` 确认 SDK/编译器版本，`sprig capabilities --json` 确认语言版本和实际功能。`languageVersion: 0.8-dev` 不代表 SDK 没有发布。

下面这些已经在 `main` 上，但还不在 v0.9.0-beta.1 里：

- Java 直接调用生成的函数或 `new` 一个生成的类时，模块的顶层语句会先运行，所以顶层的 `let`、`var` 已经有值，见 [Gradle 集成](/guide/gradle#calling-from-java)。v0.9.0-beta.1 里它们还是 `null` 或 `0`，而 Fabric 模组的入口就是这样调用的。
- 文本转数字只认一种写法：整数是可选的正负号加 ASCII 数字，小数再加可选的小数部分和指数。`"1.5f"`、`"0x1p3"`、`"NaN"`、`"٣"` 这些以前能混过去的文本现在会被拒绝。`Decimal.parse` 和 `BigInt.parse` 失败时抛的是能 `catch` 的 `Error`，另外新增了 `toFloatOrNull`、`Decimal.parseOrNull` 和 `BigInt.parseOrNull`。
- 打印带环的对象（比如节点有指回父节点的字段）不再栈溢出，重复出现的对象显示成 `Node(...)`。
- 带 UTF-8 BOM 的源文件可以直接编译。
- `not in`、`?.`、`??`、`for i, x in` 这几种写法的报错会告诉你 Sprig 里怎么写。
- 数字可以写成 `1_000_000` 和 `0xFF`，字符串里可以用 `\u{1F600}` 按码点写字符，复合赋值多了 `%=`。转义写错时，报错会指出是哪一个、该怎么写。
- `match` 的一个分支可以写好几种情况：`case Day.Sat, Day.Sun:`。
- 函数里的 `var` 判空之后也收窄，到下一次赋值为止，`while node != null:` 这样的循环不用再复制到 `let`。模块级的 `var` 和字段照旧不收窄。
- `@std/nulls` 新增 `or_else_with`（值是 `null` 时才去算默认值）和 `or_throw`；`@std/lists` 新增 `flat_map`、`flatten`、`filter_map`、`compact`；新模块 `@std/maps` 提供 `entries`、`get_or`、`get_or_put`、`add_int`。在列表或映射上写了别的语言里的方法名，比如 `items.find(...)`、`stock.getOrDefault(...)`，报错会告诉你该调用哪个函数；参数漏写类型（比如 `fn(n) => n * 2`）时，报错会给出该怎么写。
- 测试文件漏写 `test.finish()` 时，只要有检查失败，程序就以状态 1 结束，不会再被算作通过。
- JVM 自己的警告和输出改走标准错误，`--json` 的输出和程序的标准输出里不会再混进别的内容。
- 打包时 `lib/sprig-runtime.jar` 只带你的程序用到的运行时类，所以没用到 SQLite、HTTP 客户端和 Web 服务的程序只链接 `java.base`：教程里的 hello 包从 63 MB 降到 57 MB。
- sprig-sqlite 新增 `sqlite.int(...)`、`sqlite.text(...)`、`sqlite.bool(...)`，参数可以写得更短。
- Java 从多个线程调用生成的代码时，模块的顶层语句运行完之后，不管哪个线程调进来，都能看到全部顶层变量。
- sprig-http 的 `Response.status` 改成了 `Int`，和 sprig-web 一致。以前是 `Int32`，代码里给它写了 `Int32` 的地方要改成 `Int`。
- sprig-web 对超过 1 MiB 的请求体返回 413，并且不把它留在内存里。`web.App(..., max_body_bytes=...)` 可以改上限，要接收更大请求体的服务现在需要自己调大。
- `==` 和 `!=` 比较两个数字或两个 `Bool` 时，不管它们从哪里来，比的都是值。以前两边都来自列表或映射、遍历它们的 `for` 循环、lambda 的参数或者判空之后的 `T?` 时，比的是对象，所以两个大于 127 的相等数字会不相等：`xs` 和 `ys` 都是 `[1000]` 时，`xs[0] == ys[0]` 是 `false`。至今发布的每个版本都有这个问题。
- 下标里可以再写下标，比如 `names[order[i]]`；下标里写了不存在的名字，也会按“名字不存在”报错。这两种情况以前都会变成内部编译器错误。
- 内置方法不再接受具名参数。以前它接受了却不管名字：`text.replace(replacement="X", target="h")` 实际是把两个参数对调了来运行的。`map`、`filter`、`forEach` 的回调，参数类型必须就是列表的元素类型；`forEach` 的回调不能有返回值，`map` 的回调必须有。局部变量不能在自己的初始化式里读自己。
- `concurrent.scope` 和 `scope_run` 的函数体因为 `Error` 以外的原因失败（比如下标越界）时，也会结束它启动的任务；`math.isqrt` 对最大的 `Int` 也能算出结果。

## 怎么验证的

发布流程已通过 Linux/macOS × JDK 21/26 的下载 SDK 验证。另在 macOS/JDK 26.0.1 上重新下载官方 ZIP、核对 SHA-256，跑通 `init → resolve → run`，并在隔离的主目录里用 `sprig upgrade` 从 v0.8.0-beta.1 升级成功。源码提交、校验值、CI 链接及验证范围见[发布验证记录（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md)。本地冒烟检查不代表 Windows 或全部编辑器交互都经过人工验证。

## 还在计划中

- 能像值一样索引的 Java 数组，以及完整的 Java 泛型
- 用 Sprig 自己来写编译器（自举）

类型检查也不能保证数值稳定性或应用逻辑正确。

## 更早的版本

v0.8 加入了 `if` 表达式、根据实参推断泛型类型参数、契约类和 `conform`、单行类、具名函数引用、错误类、可变集合的只读视图、`@std/concurrent` 的结构化 scope 和虚拟线程、`sprig build --bundle`，并把最低 JDK 从 17 提到 21。v0.7 让 lambda 可以调用会抛 `Error` 的函数，加入了函数类型上的 `throws Error` 和 `rethrows`、把 Sprig 函数当 Java 回调传、调用 Java 变长参数方法、`@std/sets`、`@std/random`、`@std/regex` 和 `@std/dates` 模块、`@std/test` 的测试运行器、`process.run`，以及会告诉你 Python、Java 或 C 的写法在 Sprig 里怎么写的报错。v0.6 加入了语言服务器、`requires T: Comparable`、`@std/lists`、`@std/nulls`、`@std/math` 和 `@std/json_codec` 模块、Gradle 插件和 Fabric 模板，以及第 5 版锁文件格式。v0.5 是第一个 Beta 版，加入了支持本地目录、Git 和 Maven 依赖的项目管理，`sprig test`，`sprig wrap`，需要显式书写的 Java 互操作，以及官方维护的命令行、HTTP、JSON、SQLite 和 Web 库。v0.4 在 v0.3 的基础上加入了代码格式化、显式的模块重导出、表达式形式的 `match`、按 Unicode 码点处理字符串、用 `sprig api` 查看模块和项目，以及 SDK 自动升级，同时集中修复了一批正确性问题。各个版本的说明都在 [`docs/releases/`](https://github.com/ColinHouse/Sprig/tree/main/docs/releases)。
