# 发布状态

当前发布的 SDK 是 [v0.10.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.10.0-beta.1)。

| 项目 | 当前状态 |
|---|---|
| SDK / 编译器 | `0.10.0-beta.1` |
| 语言版本 | `0.8-dev`，尚未冻结 |
| 运行环境 | JDK 21+；SDK 不附带 JDK |
| VS Code 插件 | Marketplace 上的 `ColinHouse.sprig-language`，版本 `0.3.1`；需单独安装 SDK |
| 许可证 | Apache-2.0 |
| 平台 | Linux 和 macOS 为发布支持平台；Windows 是实验性预览 |

这是实验性 Beta，适合试用和反馈问题，还不建议迁移生产项目。安装发布的 SDK 即可学习当前教程，无需先从源码构建；见[安装说明](/guide/getting-started)和[插件说明](/guide/editor)。

## 这个版本新增了什么

以下变化相对于 v0.9.0-beta.1，已包含在 v0.10.0-beta.1 SDK 中：

- 修复：`==` 和 `!=` 比较两个数字或两个 `Bool` 时，不管它们从哪里来，比的都是值。以前两边都来自列表或映射、遍历它们的 `for` 循环、lambda 的参数或者判空之后的 `T?` 时，之前的每个版本比的都是对象：`xs` 和 `ys` 都是 `[1000]` 时，`xs[0] == ys[0]` 是 `false`。Java 直接调用生成的函数或 `new` 一个生成的类时，模块的顶层语句会先运行，Fabric 模组的入口就是这样调用的，见 [Gradle 集成](/guide/gradle#calling-from-java)。JVM 自己的警告改走标准错误，`--json` 的输出里不会再混进别的内容。下标里可以再写下标，比如 `names[order[i]]`。
- 语言：数字可以写成 `1_000_000` 和 `0xFF`，字符串里可以用 `\u{1F600}` 按码点写字符，复合赋值多了 `%=`。`match` 的一个分支可以写好几种情况：`case Day.Sat, Day.Sun:`。函数里的 `var` 判空之后也收窄，到下一次赋值为止。文本转数字只认一种写法，另外新增了 `toFloatOrNull`、`Decimal.parseOrNull` 和 `BigInt.parseOrNull`。
- 标准库：新模块 `@std/maps` 提供 `entries`、`get_or`、`get_or_put`、`add_int`；`@std/lists` 新增 `flat_map`、`flatten`、`filter_map`、`compact`；`@std/nulls` 新增 `or_else_with` 和 `or_throw`。
- 库：sprig-web 对超过 1 MiB 的请求体返回 413，除非你设置了 `max_body_bytes`；sprig-http 响应的状态码是 `Int`；sprig-sqlite 新增 `sqlite.int(...)`、`sqlite.text(...)`、`sqlite.bool(...)`。
- 工具：打包时只带你的程序用到的运行时类；更多从别的语言带来的写法，报错会告诉你 Sprig 里怎么写。

完整变化和限制见 [v0.10.0-beta.1 发布说明（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.10.0-beta.1.md)。安装版本的具体功能以 `sprig capabilities --json` 为准。

## 从 v0.9.0 升级

Linux/macOS 的托管安装运行 `sprig upgrade`；手动解压的 SDK（包括 Windows）需要下载并校验新 ZIP。升级后在项目中运行 `sprig resolve`，更新记录编译器身份的锁文件。

大多数 Sprig 源码不用改。这次 MINOR 升级可能要改的地方：

- sprig-http：给响应状态码写了 `Int32` 的地方改成 `Int`。
- sprig-web：要接收超过 1 MiB 请求体的服务，在 `App` 上设置 `max_body_bytes`。
- 有几种以前能通过的程序现在会被编译器拒绝：给内置方法传具名参数；`map`、`filter`、`forEach` 的回调参数类型不是列表的元素类型；局部变量在自己的初始化式里读自己。
- 不是普通数字的文本，比如 `"1.5f"`、`"NaN"`，不再能转成数字。
- 错误码、改法和工具输出上的变化见发布说明的[升级部分（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.10.0-beta.1.md#upgrade-from-v090-beta1)。

## 网站、源码和发布版

网站跟随 `main`。教程中的 `Data`、`.with(...)`、`priv`、局部函数、参数默认值、多行字符串、`Bytes` 和 HTTP 流需要 v0.11.0-beta.1 的源码版。v0.10.0-beta.1 还不支持这些写法。你可以先看[升级说明](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/v0.11.0-beta.1.md)。

用 `sprig version` 确认 SDK/编译器版本，`sprig capabilities --json` 确认语言版本和实际功能。`languageVersion: 0.8-dev` 不代表 SDK 没有发布。

## 怎么验证的

发布流程已通过 Linux/macOS × JDK 21/26 的下载 SDK 验证。另在 macOS/JDK 26.0.1 上重新下载官方 ZIP、核对 SHA-256，跑通 `init → resolve → run`，并在隔离的主目录里用 `sprig upgrade` 从 v0.9.0-beta.1 升级成功。源码提交、校验值、CI 链接及验证范围见[发布验证记录（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md)。本地冒烟检查不代表 Windows 或全部编辑器交互都经过人工验证。

## 还在计划中

- 能像值一样索引的 Java 数组，以及完整的 Java 泛型
- 用 Sprig 自己来写编译器（自举）

类型检查也不能保证数值稳定性或应用逻辑正确。

## 更早的版本

v0.9 让每个项目生成的类有自己的包，所以两个 Sprig 模组可以装进同一个游戏；用 `text += part` 拼长文本的耗时和文本长度成正比；还加入了 sprig-sqlite 的作用域事务、sprig-csv 库和已弃用 Java API 的警告。v0.8 加入了 `if` 表达式、根据实参推断泛型类型参数、契约类和 `conform`、单行类、具名函数引用、错误类、可变集合的只读视图、`@std/concurrent` 的结构化 scope 和虚拟线程、`sprig build --bundle`，并把最低 JDK 从 17 提到 21。v0.7 让 lambda 可以调用会抛 `Error` 的函数，加入了函数类型上的 `throws Error` 和 `rethrows`、把 Sprig 函数当 Java 回调传、调用 Java 变长参数方法、`@std/sets`、`@std/random`、`@std/regex` 和 `@std/dates` 模块、`@std/test` 的测试运行器、`process.run`，以及会告诉你 Python、Java 或 C 的写法在 Sprig 里怎么写的报错。v0.6 加入了语言服务器、`requires T: Comparable`、`@std/lists`、`@std/nulls`、`@std/math` 和 `@std/json_codec` 模块、Gradle 插件和 Fabric 模板，以及第 5 版锁文件格式。v0.5 是第一个 Beta 版，加入了支持本地目录、Git 和 Maven 依赖的项目管理，`sprig test`，`sprig wrap`，需要显式书写的 Java 互操作，以及官方维护的命令行、HTTP、JSON、SQLite 和 Web 库。v0.4 在 v0.3 的基础上加入了代码格式化、显式的模块重导出、表达式形式的 `match`、按 Unicode 码点处理字符串、用 `sprig api` 查看模块和项目，以及 SDK 自动升级，同时集中修复了一批正确性问题。各个版本的说明都在 [`docs/releases/`](https://github.com/ColinHouse/Sprig/tree/main/docs/releases)。
