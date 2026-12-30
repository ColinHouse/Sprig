# 工具与 JSON

Sprig 只有一个命令行程序 `sprig`，所有功能都是它的子命令。它没有常驻后台的进程，连语言服务器也是一个子命令 `sprig lsp`，由编辑器自己启动。VS Code 里的支持见 [VS Code 插件](/guide/editor)。

本页使用 v0.11.0-beta.1。运行 `sprig version` 核对版本，用 `sprig capabilities --json` 查看你安装的 SDK 支持哪些功能。

## 命令一览

写代码时最常用的：

| 命令 | 作用 |
|---|---|
| `sprig check [文件]` | 只检查、不运行，一次列出所有错误 |
| `sprig run [文件] [-- 参数]` | 检查、编译并运行，`--` 后面的内容会传给程序 |
| `sprig test [路径]` | 用 `--filter` 筛选测试。文件互相独立时，试试 `--jobs 4` 并行跑四个文件 |
| `sprig build [文件]` | 生成 Java 源码和 class 文件 |
| `sprig build --bundle [--archive]` | 打出一个自带 Java 运行时的目录，没装 JDK 的机器也能运行，见下面 |
| `sprig fmt <文件或目录>` | 格式化代码，加 `--check` 只检查、不修改 |

项目和依赖：

| 命令 | 作用 |
|---|---|
| `sprig init [目录]` | 新建项目 |
| `sprig resolve` | 解析依赖，写入 `sprig.lock` |
| `sprig add`、`sprig remove` | 添加、删除依赖，见[项目](/guide/projects) |
| `sprig project` | 查看项目信息 |
| `sprig deps` | 列出声明的依赖 |
| `sprig search [文本]` | 列出注册表里的包 |
| `sprig publish --registry 目录 ...` | 在本地注册表目录里写入发布条目，见[项目](/guide/projects) |

查资料：

| 命令 | 作用 |
|---|---|
| `sprig explain <错误码>` | 解释一个错误码：原因、修法、正反例 |
| `sprig codes` | 列出所有错误码 |
| `sprig help [主题]` | 语法速查；不带主题时会列出所有主题 |
| `sprig api <Java 类>` | 查看一个 Java 类在 Sprig 里的签名 |
| `sprig api <模块.spr>` | 查看一个 Sprig 模块对外提供哪些声明，以及每个声明上方写的注释 |
| `sprig capabilities` | 查看当前编译器实现了哪些功能 |
| `sprig doctor` | 检查 JDK 和编译器等环境 |

其他：

| 命令 | 作用 |
|---|---|
| `sprig from-json a.json b.json --name Parcel --out src/parcel.spr` | 用 JSON 样本生成类和读写函数，见[第 20 章](/tutorial/ch20-stdlib) |
| `sprig codec src/price.spr --out src/price_json.spr` | 为现有的类生成 JSON 读写函数 |
| `sprig wrap <Java 类> --out <文件>` | 为 Java 类生成 Sprig 包装代码，见 [JVM 互操作](/guide/jvm-interop) |
| `sprig upgrade` | 升级 SDK；加 `--check` 只看有没有新版本 |
| `sprig lsp` | 给编辑器用的语言服务器，见[语言服务器](#语言服务器) |
| `sprig version` | 显示版本号 |

在项目里，`check`、`run`、`build` 可以不写文件名，默认使用项目的入口。`check`、`build`、`run`、`api`、`wrap` 和 `doctor` 都能用 `--classpath` 加入本地的 JAR 或目录，可以写多次。这个参数只使用你给的路径，不会下载任何东西。

## 几个常用选项

- **`check --syntax-only`**：`check` 本来就不生成代码；加上这个选项更快，只检查词法、缩进和语法。
- **`run --keep`**：保留生成的 Java 文件，方便查看。
- **`test --jobs 4`** 同时跑最多 4 个文件，结果按路径排列。测试共享项目目录。临时文件用 `testing.temp_dir()` 隔开。如果几项测试会同时写同一个数据库，或者绑定同一个端口，保留默认的串行执行。 v0.11.0-beta.1 并行检查 Java 泛型时可能误报返回类型错误。多个文件使用 `@std/jvm.spr` 时建议运行 `sprig test`，暂时省略 `--jobs`。
- **`run --no-cache`** 强制重新编译。正常运行时，Sprig 比对源码、导入、项目和锁文件、类路径、编译器和运行时。内容没变，就能跳过解析、类型检查和 javac，程序仍在新的 JVM 里运行。类路径里的目录按文件检查，重新编译 Java 类也会使缓存失效。
- **`SPRIG_JAVAC_CACHE`** 可以设为缓存目录，默认 `~/.sprig/cache/javac`，保留最近 64 个程序。设为 `off` 会关闭程序缓存和启动器的 AppCDS 归档。换用其他版本的 JDK 时，首次运行会把运行时编译到 `~/.sprig/cache/runtime`。首次执行 `check`、`build`、`run` 或 `test` 时，启动器可能会创建共享类归档。如果 JDK 缺少基础归档，Sprig 仍能正常启动，程序缓存也照常工作。测速时，单独记录第一次的耗时，再分别测原样重跑和改一行后重跑。
- **`run --stacktrace`**：程序运行时出了没被捕获的错误，Sprig 会报 `SPR-RUNTIME-ERROR` 或 `SPR-RUNTIME-EXCEPTION`，并指出是源码的哪一行；错误出在 `@std` 的函数里时，指的是你调用它的那一行。需要完整的 JVM 堆栈时，加上这个选项。
- **`build -d <目录>`**：`build` 默认输出到 `sprig-build/`，`-d` 可以换个目录。检查没通过时不会生成 class 文件。
- **`build --emit-java-only`**：只做静态检查和生成 Java，不调用 javac。项目的类生成在 `sprig.user.<项目名>` 这个包里（项目名里 Java 包名不能用的字符换成 `_`），项目之外的单个文件生成在 `sprig.user` 里。加 `--json` 时，结果里会有 `javaSources`、`mainClass`、`generatedPackage`、`runtimePackage` 和 `javacInvoked: false`。
- **`build --emit-java-only --with-runtime`**：把运行时的 Java 源码也一起写出来，放在 `sprig.user.<项目名>.runtime`，生成的代码就用这一份。这样得到的源码树可以交给别的构建工具单独编译，和同一个 JVM 里其他用 Sprig 构建的程序没有同名的类。Gradle 插件用的就是它。加 `--json` 时结果里多一项 `runtimeSources`。
- **`build --bundle`**：在 `build` 的输出目录里再写一个 `<名字>/` 目录（名字是 `--bin`、项目名或文件名），交给没装 Java 的人也能运行：`bin/<名字>` 是 POSIX sh 启动器，`bin/<名字>.cmd` 是 Windows 启动器；`lib/` 里是程序的 jar、Sprig 运行时和锁文件里的全部 jar（Maven 依赖也在，按坐标命名）；`runtime/` 是用 jlink 从这些 jar 实际用到的模块做出来的 Java 运行时镜像，`runtime/legal/` 里的 JDK 许可声明原样保留（OpenJDK 的 GPLv2 + Classpath Exception 允许连同声明一起分发）。启动器在你当前的目录里运行程序，原样转发参数和退出码，并把程序自己的类做成 class-data-sharing 归档放在用户缓存目录里，第二次启动更快。两个启动器的标准输出和标准错误都是 UTF-8（Windows 的旧控制台显示乱码时先 `chcp 65001`）；从别的程序启动 `bin\<名字>.cmd` 时直接传启动器路径和参数，不要套一层 `cmd /c` 再逐个加引号，那样 cmd.exe 会按它自己的规则去掉首尾的引号。打包时不会运行你的程序。**镜像只能在构建它的操作系统和 CPU 架构上运行**，命令输出会写明是哪个平台；要给别的平台就在那个平台上构建。加 `--archive` 会在旁边再写一个 `<名字>.zip`，解压后启动器照样可执行。需要完整的 JDK：有 `jdeps` 和 `jlink`，再加上 `jmods/` 目录，或者是 jlink 能直接取用的 JDK 24+ 运行时（Temurin 的 JDK 26 没有 `jmods/`，也能用）。缺工具报 `SPR-BUNDLE-TOOLS`，`jdeps` 分析失败报 `SPR-BUNDLE-JDEPS`，jlink 用不了这个 JDK 或者 jlink 失败报 `SPR-BUNDLE-LAYOUT`，每个都带修法。详见 [bundle 说明（英文）](/en/reference/projects/bundle)。

如果程序定义了 `func main`，但运行时没有输出，也没有任何顶层语句或其嵌套代码块调用 `main`，`run` 会给出提示；嵌套的 `if`、`try` 等代码块里的调用也会计入。

每个错误码的含义都可以用 `sprig explain` 查，完整列表见[错误码（英文）](/en/reference/tooling/diagnostic-codes)。

## JSON 输出

几乎每个命令都能加 `--json`。加了以后，标准输出里只有一个 JSON 文档，程序运行失败时也是这样。程序打印的内容放在 `programOutput` 里，错误放在 `diagnostics` 里，两者不会混在一起。从 v0.6.0-beta.1 开始，程序写到标准错误的内容放在 `programErrorOutput` 里；用 `--json` 运行时，程序读到的标准输入是空的。

成功运行一个打招呼的小程序：

```json
{
  "schemaVersion": 1,
  "toolVersion": "sprig-compiler 0.11.0-beta.1",
  "command": "run",
  "exitCode": 0,
  "programOutput": "Hello, Ada!\n",
  "environment": {"classpath": []},
  "diagnostics": []
}
```

再看一个检查失败的例子。下面这段代码漏掉了 `Square`：

<<< @/snippets/guide/tooling_missing_case.spr

普通输出是这样的：

```text
SPR-MATCH-NONEXHAUSTIVE [FLOW] main.spr:6:12: Missing case: Shape.Square
  hint: Add 'case Shape.Square:' (there is no default case)
1 error(s); run 'sprig explain <code>' for details on a diagnostic code.
```

加上 `--json` 以后（`uri` 本来是完整的 `file:` 路径，这里缩短了）：

```json
{
  "schemaVersion": 1,
  "toolVersion": "sprig-compiler 0.11.0-beta.1",
  "command": "check",
  "exitCode": 1,
  "environment": {"classpath": []},
  "diagnostics": [
    {
      "code": "SPR-MATCH-NONEXHAUSTIVE",
      "phase": "FLOW",
      "severity": "error",
      "uri": "file:///.../main.spr",
      "range": {
        "start": {"line": 5, "character": 11},
        "end": {"line": 7, "character": 51}
      },
      "message": "Missing case: Shape.Square",
      "hint": "Add 'case Shape.Square:' (there is no default case)",
      "relatedHelp": "match",
      "repair": {
        "kind": "add-explicit-case-for-every-missing-case",
        "machineApplicable": false
      },
      "related": [],
      "suggestedEdits": []
    }
  ]
}
```

注意 JSON 里的行号和列号从 0 开始，所以 `"line": 5, "character": 11` 就是普通输出里的第 6 行第 12 列。`relatedHelp` 告诉你该看 `sprig help` 的哪个主题。提示归结为一处机械改写时——比如缺一行 `import "@std/files.spr" as files`，或者函数头要加 `throws Error`——`suggestedEdits` 会直接给出范围和替换文本，照着应用即可。在编辑器里，[语言服务器](#语言服务器)会把同样的改写做成快速修复。

退出码的规则：

- 命令行参数写错，或者工具本身出错，返回 `2`。
- 源码错误和运行时错误，一般返回 `1`。
- `run` 会把程序自己的退出码原样传出来，所以程序主动退出时，也可能返回 `2` 或别的值。从 v0.6.0-beta.1 开始，程序用 `@std/process` 的 `process.exit` 指定退出码；同一个模块还有写标准错误的 `print_error`，以及读标准输入的 `read_line`、`read_lines`、`read_all`。文本模式只传回退出码，不附加编译器错误说明；JSON 模式会用 `SPR-PROGRAM-EXIT` 表示非零退出，程序的退出码记在 `data.programExitCode` 里。

## 给 AI 助手用

- 运行之前先跑 `sprig check --json`。它只做解析、名字和类型检查，不生成也不执行代码，是最快、最可靠的一道检查。
- 每个错误都带着固定的错误码和所属阶段：命令、项目和依赖的问题是 `CLI`，其余是 `LEX`、`SYNTAX`、`NAME`、`TYPE`、`FLOW`、`JVM`、`RUNTIME`。源码里的错误有准确的位置，很多还带有 `hint`，说明下一步该怎么改。
- `run --json` 把程序输出和错误分开，程序运行失败时也能拿到可以解析的结果。

完整的工作方式见[和 AI 助手一起写代码](/guide/agent-workflow)。

## 格式化

`sprig fmt 文件.spr` 会直接格式化文件；`sprig fmt --check . --json` 只检查、不修改，适合放进 CI。格式化会保留注释，结果是确定的，没有配置项，也不会激进地折行。除了 `fmt`，其他命令都不会改动你的源码。详见[格式化（英文）](/en/reference/tooling/formatter)。

## 语言服务器

`sprig lsp` 通过标准输入输出说 Language Server Protocol（LSP），Neovim、Helix 这类编辑器可以直接用它，[VS Code 插件](/guide/editor)也会自动启动它。它是 v0.6.0-beta.1 新加的。

输入 `Point(` 后请求补全，编辑器会列出还没填的构造字段。对缺分支的 `match` 语句，快速修复能补上分支。每个分支先放一个会失败的断言，运行时走到那里，你就知道哪一段还没写。

在项目里给字段改名时，F2 会同时更新声明、构造参数和引用。移除未使用的导入前，语言服务器会检查初始化有没有副作用。语句还没写完时，参数提示仍能工作，部分跳转也能用上一次检查的结果。

编辑器怎么配置、每项功能的细节，见[语言服务器参考（英文）](/en/reference/tooling/lsp)。

## 还没有的

下面这些都还在计划中，目前没有实现：

- 中心托管的包仓库（带账号和上传）：现在的注册表是 Git 或本地目录里的索引，发布靠向 `registry/` 开 pull request，见[项目](/guide/projects)
- 增量检查

早期的设计提案见 [Agent 工具协议（英文）](https://github.com/ColinHouse/Sprig/blob/main/docs/history/design-kit/AGENT_TOOL_PROTOCOL.md)。它只是历史提案，不代表现状。`sprig api` 能查到什么、查不到什么，见 [JVM 互操作参考（英文）](/en/reference/jvm/interop)。
