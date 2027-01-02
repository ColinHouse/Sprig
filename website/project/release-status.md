# 发布状态

当前发布的 SDK 是 [v0.11.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.11.0-beta.1)。

| 项目 | 当前状态 |
|---|---|
| SDK / 编译器 | `0.11.0-beta.1` |
| 语言版本 | `0.8-dev`，尚未冻结 |
| 运行环境 | JDK 21+；SDK 不附带 JDK |
| VS Code 插件 | Marketplace 上的 `ColinHouse.sprig-language`，版本 `0.3.1`；需单独安装 SDK |
| 许可证 | Apache-2.0 |
| 平台 | 支持 Linux 和 macOS。Windows 仅供本地试用 |

跟着教程学习，先[安装 SDK](/guide/getting-started)，再按需[配置编辑器](/guide/editor)。这是实验性的 Beta，语言规则还会变化。

## 这个版本新增了什么

如果你已经会写小脚本，可以从[第 25 章](/tutorial/ch25-local-ui)开始。给一组计数加三个按钮，试试在浏览器里更新它们。SDK 还带了一个更完整的例子 [Gateboard](/examples)，可以对比两份测试日志。

| 你想做的事 | 先试试 | 例子 |
|---|---|---|
| 复制一条记录，只改一个字段 | `conform Task to Data` 和 `task.with(done=true)` | [第 11 章](/tutorial/ch11-classes) |
| 把回调写成几行，读外层的参数 | 在函数里声明 `func`，把它的名字传给 `map` | [第 15 章](/tutorial/ch15-functions-as-values) |
| 减少重复的实参 | 给末尾参数写默认值。直接调用时可以省略它们 | [第 7 章](/tutorial/ch07-functions) |
| 限制只能在本文件使用的声明 | 写 `priv`，通过公开函数提供操作 | [第 18 章](/tutorial/ch18-modules-projects) |
| 从两份 JSON 样本生成类和读写函数 | `sprig from-json`，已有类就用 `sprig codec` | [第 20 章](/tutorial/ch20-stdlib) |
| 传文件、存二进制内容、逐条接收事件 | `Bytes`、`sqlite.blob`、`http.stream_events` | [Web 和 SQLite](/guide/web-sqlite) |
| 缩短独立测试的等待时间 | `sprig test --jobs 4`，共享数据库的测试保留串行 | [命令行工具](/guide/tooling) |

v0.11.0-beta.1 有一个[并行检查问题](https://github.com/ColinHouse/Sprig/pull/312)。多个测试文件同时用到 Java 泛型时，可能在 `@std/jvm.spr` 里看到 `SPR-TYPE-RETURN`。这个版本请用默认的 `sprig test` 逐个运行这些文件。

还可以用三引号写[多行文本](/tutorial/ch04-text)，用一个 `catch` [处理多种错误](/tutorial/ch14-errors)，让[泛型调用](/tutorial/ch16-generics-contracts)从当前位置需要的返回类型补齐信息。编辑器可以在同一个项目里跨文件改名、补全构造字段，或为缺失的 `match` 分支插入会失败的断言。插入后要写完各个分支。

## 从 v0.10.0 升级

用安装脚本装过 SDK 的话，在终端里执行下面三步。

```sh
sprig upgrade --check
sprig upgrade
sprig version
```

如果之前手动解压过 ZIP，按[安装说明](/guide/getting-started)下载并校验新包。`sprig version` 应该显示 `sprig-compiler 0.11.0-beta.1`。`sprig.toml` 里的 `language = "0.8"` 不用改。

在项目根目录运行 `sprig resolve`、`sprig check` 和 `sprig test`。编译器升级后，锁定的库不会自动切到新版本。按[包安装表](/guide/projects)核对需要的库。下面几处值得先查。

- `Data` 和 `Bytes` 是保留类型名，`priv` 是关键字。旧代码用了这些名字，先改名。
- 映射的键和集合的元素按内容比较时，内部也不能包含浮点数。比如 `List[Float]` 不能再当键。试试[用整数坐标做键](/tutorial/ch09-maps-sets)。
- 旧代码若直接访问库里已经私有的字段，改用公开方法。`sprig api` 可以查看能从其他模块调用的声明。
- 对 SQLite 参数做 `match` 时，补上 `Parameter.Blob`。查询返回 REAL 会整条失败，带 `RETURNING` 的写入也会回滚。
- 列表库里的 `Pair`、`Group`、`Indexed`，以及 `maps.Entry` 和 `json.Member` 改为按内容比较。检查用这些值去重或做键的地方。数据类和变体里的只读集合字段在构造时会取快照。

完整的[升级说明](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/docs/releases/v0.11.0-beta.1.md#upgrade-from-v0100-beta1)列出了诊断码和改写方式。

## 怎么验证的

发布流程用同一个 SDK ZIP，在 Linux 和 macOS 上分别用 JDK 21、26 验证。下载后还核对了 SHA-256，在独立目录里从上版升级，并用下载的 SDK 运行教程。详见[验证记录](https://github.com/ColinHouse/Sprig/blob/main/docs/releases/validation.md)。

## 使用范围

`sprig-ui` 在本机进程里保存各个浏览器会话的状态，重启后清空。这个版本仍然生成 Java。没有 JavaScript 编译目标，也没有内置的浏览器端状态管理。详见[已知限制](/en/reference/language/known-limitations)。

## 发布后主分支的变化

想在不开浏览器的情况下测试按钮和表单，可以用[主分支的 `sprig-ui`](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-ui/README.md#test-a-page-without-a-browser)。`ui.test_session` 让你按按钮文字提交表单，`ui.map_messages` 把子组件的消息交给父组件处理。这两个接口是在 v0.11.0-beta.1 发布后新增的。[第 25 章](/tutorial/ch25-local-ui)里的计数器仍然可以用下载包运行。

[Rowcheck](/examples) 用 `sprig-reconcile` 核对两份 CSV，逐条查看差异并保存审核进度。你也可以在脚本里复用同一套规则。`sprig-ui` 加了表格、下拉选择和当前会话专用的下载链接。只有上下文能唯一确定类型时，才可以[省略 lambda 参数的类型](/tutorial/ch15-functions-as-values)。这些变化需要你从源码构建编译器。

主分支还可以在调用和回调里写[短 `if` 表达式](/tutorial/ch05-if)。[`lists.map_indexed`](/tutorial/ch15-functions-as-values) 同时给你下标和元素，表格行的类型也能传给回调里新建的列表或字典。用 [`ui.FilePicker` 和 `ui.Fields`](/tutorial/ch25-local-ui) 可以回填文件和选项，用 `bytes.utf8_length` 检查字节上限时不用先编码整段文本。

[用列表或映射当键](/tutorial/ch09-maps-sets)时，映射会记住写入时的内容。键类型可空时，也可以用 `table[null] = value` 赋值。`sprig-csv` 现在能保留第一个字段开头的 `U+FEFF`。`@std/json` 会把落单的 UTF-16 代理码元写成转义序列，避免用 UTF-8 传输时变成问号。

在 [Rowcheck](/examples) 里点 **Save rules**，你可以把同一份核对规则用于下一批 CSV，也可以用 `--check` 离线核对。

在[第 19 章](/tutorial/ch19-testing)里，你可以用 `requires` 和 `ensures` 写下函数要遵守的条件。用 `sprig test --contracts` 找反例、保存回归测试，还能拿旧规则检查当前实现。想自己选输入，就用 `@std/property`。用实验性的 `sprig prove` 检查小型纯函数的所有合法输入。加上 `--against HEAD`，还能检查旧版允许的调用是否仍然有效。

## 更早的版本

[v0.10.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.10.0-beta.1) 加入了 `@std/maps`，把 HTTP 状态码改为 `Int`，还为 Web 请求体加了默认大小限制。其他版本可以在[发布历史](https://github.com/ColinHouse/Sprig/releases)里找到。
