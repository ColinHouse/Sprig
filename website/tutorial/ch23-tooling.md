# 23. 工具链与 AI 助手

`sprig` 不只是一个"运行按钮"。它随时愿意回答：这个错是什么意思？这门语言有没有某个功能？这个 Java 方法在 Sprig 里怎么调？这一章学会向编译器提问，以及怎么让 AI 编程助手也养成先问编译器的习惯。

这一章你会学到：

- `check` 和 `run` 的分工，一条报错的每一部分怎么读；
- `explain`、`help`、`api`、`capabilities`、`doctor` 这些命令；
- 几乎所有命令都支持的 `--json` 输出；
- `fmt` 格式化，以及编辑器背后的 `sprig lsp`；
- `build --bundle` 把程序打成不依赖 Java 的目录；
- 和 AI 助手一起写 Sprig 的几条经验。

## 23.1 先 check，再 run

**为什么。** 运行一个程序之前，编译器已经能找出所有静态错误。改代码的循环是：改，`sprig check`，读报错，再改；只想看运行结果时才 `sprig run`。

看一个故意写错的小程序：

<<< @/snippets/book/ch23_broken.spr

```text
SPR-NUM-MIXED [TYPE] main.spr:1:7: Operator '+' has no implicit conversion between Int and Float (expected matching numeric families, actual Int and Float)
  hint: Convert the Int side: 1.toFloatExact().
1 error(s); run 'sprig explain <code>' for details on a diagnostic code.
```

一条报错由六部分组成，从上往下读：

- `SPR-NUM-MIXED`：**错误码**。稳定不变，可以拿去搜索或交给 `sprig explain`。
- `[TYPE]`：**类别**，说明问题出在编译的哪一步。常见的有 `SYNTAX`（语法）、`NAME`（名字）、`TYPE`（类型）、`FLOW`（控制流）、`RUNTIME`（运行时）、`JVM`（Java 互操作）。
- `main.spr:1:7`：**文件:行:列**。列从 1 开始数，1:7 就是第一行第 7 个字符，`+` 的位置。
- 一句话说明，后面括号里是 `expected`（期望什么）和 `actual`（实际得到什么）。
- `hint:`：一条可以直接照做的修法。
- 末尾的 `1 error(s)` 是汇总；`check` 会一次列出所有错误，不是遇到第一个就停。上面这个文件如果写两个错，两段报错都会打印出来。

## 23.2 看不懂就 explain

**为什么。** 错误码背后有完整的解释：为什么有这条规则、常见写法、安全的修法、正反例。`sprig explain 错误码` 打出来：

```text
$ sprig explain SPR-FLOW-THROWS
SPR-FLOW-THROWS: A recoverable error must be declared with throws or caught.
Why it matters: Checked errors are visible at every call site; nothing fails silently.
Common causes:
  - A call may throw Error or a checked Java exception that this function neither catches nor declares.
Safe fixes:
  - Wrap the call in try/catch, or add throws to the function signature and propagate.
Good:
  import "@std/files.spr" as files
  func load(path: String) -> String throws Error:
      return files.read_utf8(path)
Bad:
  import "@std/files.spr" as files
  func load(path: String) -> String:
      return files.read_utf8(path)
```

运行 `sprig codes` 可以浏览所有诊断码。要让编辑器或脚本读某个码的解释，试试 `sprig explain SPR-FLOW-THROWS --json`。

## 23.3 忘了语法就 help

**为什么。** 语言手册就在编译器里，而且是和编译器一起测试的。`sprig help` 不带参数列出所有命令和主题（`language`、`types`、`strings`、`functions`、`classes`、`variants`、`match`、`nullability`、`errors`、`collections`、`numerics`、`modules`、`jvm`、`conform`、`generics`、`concurrency`、`projects`、`dependencies`、`agents`、`api`、`upgrade`、`fmt`、`testing`、`build`、`wrap`、`lsp`）。

随便挑一个主题：

```text
$ sprig help fmt
Sprig fmt (language 0.8-dev)
Syntax:
  sprig fmt file.spr
  sprig fmt .
  sprig fmt --check file.spr --json
Rules:
  - Canonical deterministic comment-preserving formatting
  - four spaces per block
  - no configuration
  - no aggressive wrapping
  - explicit command only
  - parse failures preserve original files
Example (Sprig source repository): docs/tooling/formatter.md
```

每个主题都有语法、规则和一个来自仓库、真实编译过的例子。加上 `--json` 就是给程序读的版本。

## 23.4 不确定 Java 怎么调就 api

**为什么。** Java 方法的签名一个 `?` 能改变你的写法。`sprig api 类名 --member 方法名` 直接告诉你 Sprig 看到的样子：

```text
$ sprig api java.time.LocalDate --member parse
Java API: java.time.LocalDate
constructors:
staticMethods:
  public static java.time.LocalDate java.time.LocalDate.parse(java.lang.CharSequence) => parse(CharSequence) -> LocalDate?
  public static java.time.LocalDate java.time.LocalDate.parse(java.lang.CharSequence,java.time.format.DateTimeFormatter) => parse(CharSequence, DateTimeFormatter) -> LocalDate?
instanceMethods:
fields:
```

箭头左边是 Java 的声明，右边是 Sprig 的签名；`LocalDate?` 末尾的问号告诉你结果要判空（第 21 章）。

Sprig 自己的模块也能查：

```text
$ sprig api @std/lists.spr --member sort_by
Sprig module: @std/lists.spr
path: .../std/lists.spr
declarations:
  function sort_by
    # Stable: items with equal keys keep their input order. Keys use the same
    # order as MutableList.sort(), so Float keys put -0.0 before 0.0 and NaN last.
    sort_by(items: List[T], key: fn(T) -> K throws Error): List[T]
```

`api` 只读签名，从不执行程序。

## 23.5 一切都有 JSON

把 23.1 的程序存成 `main.spr`，运行 `sprig check main.spr --json`。编辑器用 `range` 来画波浪线，脚本可以根据 `code` 选择下一步。示例用 `...` 省略本机路径。

```json
{
  "schemaVersion": 1,
  "toolVersion": "sprig-compiler 0.11.0-beta.1",
  "command": "check",
  "exitCode": 1,
  "environment": {"classpath": []},
  "diagnostics": [
    {
      "code": "SPR-NUM-MIXED",
      "phase": "TYPE",
      "severity": "error",
      "uri": "file:///.../main.spr",
      "range": {"start": {"line": 0, "character": 6}, "end": {"line": 0, "character": 13}},
      "message": "Operator '+' has no implicit conversion between Int and Float",
      "expectedType": "matching numeric families",
      "actualType": "Int and Float",
      "hint": "Convert the Int side: 1.toFloatExact().",
      "relatedHelp": "numerics",
      "repair": {"kind":"make-numeric-conversion-explicit","machineApplicable":false},
      "related": [],
      "suggestedEdits": []
    }
  ]
}
```

文字里有的，JSON 里都有，而且更精确：`range` 的字符位置是给编辑器画波浪线用的（注意 JSON 里的 `line` 和 `character` 都从 0 数起，而 `sprig check` 打印的行列从 1 数起，所以同一个位置是 `1:7` 和 `"line": 0, "character": 6`），`relatedHelp` 给出可以继续运行 `sprig help numerics` 的主题，`repair.kind` 是机器可读的修法分类。

运行 `sprig capabilities` 可以查看编译器版本、最低 JDK、可用命令和内置类型。先看输出的前四行。

```text
$ sprig capabilities
Sprig compiler 0.11.0-beta.1 / language 0.8-dev
JDK minimum: 21
Commands: help, version, check, build, run, test, codes, explain, capabilities, api, wrap, codec, from-json, doctor, init, resolve, add, remove, search, publish, project, deps, upgrade, fmt, lsp
Types: Int, Int32, BigInt, Float, Float32, Decimal, Bool, String, Bytes, Unit
```

`capabilities --json` 还给每个"没有的功能"配一段替代方案。比如问"有元组吗"（`tuples` 节选）：

```json
"tuples": {
  "supported": false,
  "alternatives": [
    "a one-line class with named fields: class Pair(first: Int, second: Int), built as Pair(first=1, second=2)",
    "variants with named fields"
  ],
  "helpTopic": "language"
}
```

运行 `sprig doctor` 核对环境。下面用的是 macOS 和 JDK 26，你的 Java 版本、发行商和路径可能不同。重点看 `javacAvailable` 是否为 `true`，以及 `javaVersion` 是否达到 `jdkMinimum`。

```text
$ sprig doctor
schemaVersion: 1
compilerVersion: 0.11.0-beta.1
languageVersion: 0.8-dev
jdkMinimum: 21
javaVersion: 26.0.1
javaHome: .../Contents/Home
javaVendor: Oracle Corporation
javacAvailable: true
platform: Mac OS X aarch64
cacheRoot: .../.sprig
```

要打包，先到 `javaHome` 指向的目录里找 `bin/jdeps` 和 `bin/jlink`。运行 `build --bundle` 时会检查这两个工具。在项目目录里，`sprig project --json` 会告诉你入口在哪、锁文件是否最新。用 `sprig deps --json` 查看依赖细节。

```text
$ sprig project --json
{
  "schemaVersion": 1,
  "command": "project",
  "exitCode": 0,
  "project": {
    "schemaVersion": 1,
    "root": ".../demo",
    "name": "demo",
    "version": "0.1.0",
    "language": "0.8",
    "source": "src",
    "entry": "src/main.spr",
    "binaries": [],
    "exports": [],
    "manifest": ".../demo/sprig.toml",
    "lockfile": ".../demo/sprig.lock",
    "lockStatus": "current",
    "sprigDependencies": [],
    "jvmDependencies": [],
    "dependencyResolution": "not-needed",
    "resolvedSprigDependencies": 0,
    "resolvedJvmDependencies": 0,
    "generatedPackage": "sprig.user.demo",
    "cacheRoot": ".../.sprig",
    "gitAvailable": true
  }
}
```

## 23.6 格式化：fmt

**为什么。** 格式统一以后，diff 里只剩真正的改动。`sprig fmt` 有唯一的规范格式，没有配置项。

```sprig
func   add( a :Int,b:Int )->Int:
      return a+b
print(add(1,  2))
```

```text
$ sprig fmt --check messy.spr
Would format .../messy.spr
$ sprig fmt messy.spr
Formatted .../messy.spr
```

结果：

```sprig
func add(a: Int, b: Int) -> Int:
    return a + b
print(add(1, 2))
```

唯一没被重写的"格式"是注释里的文字；`--check` 只检查不修改，`--json` 会列出哪些文件需要改（`changedFiles`）。它可以对整个目录运行：`sprig fmt .`。

## 23.7 编辑器：sprig lsp

编辑器里的诊断、悬停提示、跳转定义、补全、重命名，全部来自同一个编译器，通过 `sprig lsp` 语言服务器提供。`sprig help lsp` 的规则列表就是它的功能清单：

```text
$ sprig help lsp
Sprig lsp (language 0.8-dev)
Syntax:
  sprig lsp
  sprig lsp --stdio
  sprig lsp --classpath build/classes/java/main
Rules:
  - Language Server Protocol over standard input and output, for any LSP client
  - diagnostics, hover, go to definition, references, document symbols, completion, signature help, semantic tokens, formatting, rename and quick fixes come from the same parser, resolver and checker as sprig check
  - a file inside a sprig.toml project uses that project's locked dependencies and classpath, and nothing is resolved or downloaded
  - unsaved buffers of open files are read instead of the files on disk
  - on syntax errors hover, definition and references can use unchanged lines of the last checked version, and the outline keeps the last version that parsed
  - signature help checks a temporary completed call and supports missing closing parentheses, nested calls and strings containing commas
  - Sprig declaration signatures and public Java overload candidates are shown, with placeholder names for unnamed Java parameters
  - semantic tokens classify resolved names and clear on syntax or name-resolution errors
  - rename checks local names and declarations within one project by reanalyzing the edits together
  - a quick fix is a code action that applies one of the suggestedEdits of a diagnostic under the cursor, computed from the current text, never from diagnostics the client sends
  - references search the open files and the files of the same project that mention the name, and warn when the 200-file analysis limit makes the results incomplete
  - positions use UTF-16 code units, as LSP requires
Example (Sprig source repository): docs/tooling/lsp.md
```

装好[VS Code 扩展](/guide/editor)后，试着在函数名后输入 `(` 查看参数提示。每输入一个逗号，提示就会标出下一个参数。编辑器会读取未保存的修改，命令行检查的是磁盘上的版本。

## 23.8 打包：build --bundle

`sprig run` 需要本机有 JDK。输入没变时，它可以复用上次编译的结果。要把程序发给没装 Java 的人，运行 `sprig build --bundle`，把程序、运行时、已锁定的依赖和 `jlink` 裁剪过的 Java 运行环境放进同一个目录。

把 `print("hello from a bundle")` 保存为 `hello.spr`。下面是在 macOS 和 JDK 26 上的输出，文件大小会随平台和 JDK 变化。

```text
$ sprig build hello.spr --bundle --archive
Built hello.spr -> .../sprig-build
  Java sources: .../sprig-build/java
  Classes:      .../sprig-build/classes
  Main class:   sprig.user.$M_hello
  Bundle:       .../sprig-build/hello
    run it with .../sprig-build/hello/bin/hello (or hello.cmd on Windows)
    lib/ 47 KB; runtime/ 57 MB, modules java.base
    the bundle runs only on Mac OS X aarch64, the platform that built it
  Archive:      .../sprig-build/hello.zip
```

输出目录长这样：

```text
sprig-build/hello/
  README.txt
  bin/hello           Linux、macOS 的启动脚本
  bin/hello.cmd       Windows 的启动脚本
  lib/hello.jar       程序自己的类
  lib/sprig-runtime.jar   程序用到的 Sprig 运行时类
  runtime/            jlink 生成的 Java 运行时
```

启动脚本从**你当前所在的目录**运行程序，原样转发参数，退出码就是程序的退出码：

```text
$ ./sprig-build/hello/bin/hello
hello from a bundle
```

几条要知道的限制：

- 程序先被检查、编译；有错误就什么都不写，打包过程也不会运行程序。
- 运行时镜像**只能**在生成它的操作系统和 CPU 架构上跑（Linux x86-64 上打的包不能拿到 macOS 或 ARM Linux 上用）；要给每个平台各打一次。
- 使用带 `jdeps` 和 `jlink` 的完整 JDK。还需要 `jmods/` 目录，或支持直接链接的 JDK 24+ 运行时镜像。缺工具会报 `SPR-BUNDLE-TOOLS`。如果工具都在，镜像却生成不了，见[打包诊断（英文）](/en/reference/projects/bundle)。
- `--archive` 再打一个 zip 便于分发（上面的例子是 24 MB）；不加时只有目录。
- 不做跨平台打包、GraalVM 原生镜像和安装包。

只想看生成的 Java 代码时用 `sprig build app.spr --emit-java-only`：它跑完静态检查就写 Java，不调用 `javac`。

## 23.9 和 AI 助手一起写

Sprig 从设计之初就把 AI 编程助手当成主要用户之一：报错有稳定的错误码和精确的位置，一切命令都有 JSON。编译器的 `agents` 主题就是给助手看的：

```text
$ sprig help agents
Sprig agents (language 0.8-dev)
Syntax:
  sprig build file.spr --emit-java-only -d generated --json
  sprig capabilities --json
  sprig help match --json
  sprig api java.time.LocalDate --member of --json
  sprig api src/main.spr --json
  sprig api @pkg/module.spr --member Type.member --json
  sprig api . --json
  sprig check file.spr --json
  sprig explain SPR-CODE --json
  sprig upgrade --check
Rules:
  - Query current capabilities before generating syntax
  - use diagnostics to repair code
  - do not guess unsupported features
  - api inspects Java classes and checked Sprig modules/projects with resolved signatures and never executes application code
Example (Sprig source repository): docs/tooling/agent-guide.md
```

几条实用经验：

- **让助手先查本机的编译器。** 运行 `sprig capabilities --json`，再查要用的功能。比如读二进制文件之前，先看 `sprig help bytes --json` 里的类型和例子。
- **用诊断定位问题。** 运行 `sprig check --json`，从 `range` 找到源代码，看看有没有 `hint`。遇到陌生的错误码，比如 `SPR-FLOW-THROWS`，运行 `sprig explain SPR-FLOW-THROWS --json`。
- **测试应该被拒绝的写法。** 第 19 章用 `compile_fail` 验证编译器会报出预期的错误码。给正确的程序写运行测试，也给容易写错的地方留一个这样的例子。
- **看清你用的是哪份 SDK。** 用安装脚本装的版本可以用 `sprig upgrade --check` 查新版本，再用 `sprig upgrade` 升级。手动解压的 SDK 要[下载新版 ZIP](/guide/getting-started)，重新设置 `PATH`。如果对着解压版运行升级检查，你会看到下面的提示。

```text
$ sprig upgrade --check
sprig upgrade: this SDK is an unmanaged extracted ZIP; use scripts/install-sprig.sh to create a managed installation
```

## 本章小结

- 循环是 `check`（列全部错误）→ 读报错 → 改；`run` 只在看结果时用。
- 报错格式：错误码 `[类别] 文件:行:列` 说明 `(expected, actual)` + `hint`。
- `explain` 查错误码，`help` 查语言，`api` 查签名，`capabilities` 查"有什么、没有什么"。
- 几乎所有命令都有 `--json`；编辑器、脚本和 AI 助手读结构化输出。
- `fmt` 统一格式（`--check` 只检查）；`sprig lsp` 给编辑器提供和命令行一致的诊断。
- `build --bundle` 打出自带 Java 运行时的目录，平台要分别打；`--emit-java-only` 只生成 Java。

## 动手练习

**练习 1（简单）。** 用 `sprig explain` 查第 22 章见过的 `SPR-TYPE-CAPTURE`，写出它建议的修法。提示：命令是 `sprig explain SPR-TYPE-CAPTURE`。

::: details 参考答案
```text
$ sprig explain SPR-TYPE-CAPTURE
SPR-TYPE-CAPTURE: A lambda captures a var local; copy it into a let binding first.
Why it matters: A lambda captures the locals of its function by value, so it may only capture let bindings; top-level variables are shared, not captured.
Common causes:
  - A lambda body reads a var local.
Safe fixes:
  - Copy the var into a let binding before the lambda.
```

修法就是答案里最后一行的意思：把 `var` 先复制进一个 `let`，lambda 捕获那个 `let`。
:::

**练习 2（简单）。** 用 `sprig api` 查 `java.lang.String.strip()` 在 Sprig 里返回什么。它带问号吗？带问号意味着什么？

::: details 参考答案
```text
$ sprig api java.lang.String --member strip
Java API: java.lang.String
constructors:
staticMethods:
instanceMethods:
  public java.lang.String java.lang.String.strip() => strip() -> String?
fields:
```

返回 `String?`，带问号：Java 方法返回的引用一律当作可能为 `null`，调用之后要先判断再用（第 21 章）。
:::

**练习 3（中等）。** 用 `sprig capabilities --json` 回答：这个编译器支持元组（tuples）吗？如果不支持，它建议用什么替代？提示：在 JSON 里找 `unsupportedSyntax` 和 `featureGuidance`。

::: details 参考答案
`tuples` 出现在 `unsupportedSyntax` 里，也就是不支持。`featureGuidance` 给的两个替代是：

```json
"tuples": {
  "supported": false,
  "alternatives": [
    "a one-line class with named fields: class Pair(first: Int, second: Int), built as Pair(first=1, second=2)",
    "variants with named fields"
  ],
  "helpTopic": "language"
}
```

也就是用一行类或带字段的 variant 代替（第 11、12 章）。
:::

**练习 4（稍难）。** 给一个只 `print("hi")` 的程序打包并运行它，不经过 `sprig run`。提示：`sprig build hi.spr --bundle`，然后用输出目录里的 `bin` 脚本。

::: details 参考答案
```text
$ sprig build hi.spr --bundle
...
  Bundle:       .../sprig-build/hi
    run it with .../sprig-build/hi/bin/hi (or hi.cmd on Windows)
    ...
$ ./sprig-build/hi/bin/hi
hi
```

启动脚本在当前目录运行程序，不需要 PATH 上有 Java。注意只能在本机平台运行，换平台要重新打。
:::

下一章：[综合项目：记账](/tutorial/ch24-project-ledger)——把全书的内容合成一个完整程序。
