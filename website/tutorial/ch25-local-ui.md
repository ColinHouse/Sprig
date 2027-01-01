# 25. 给程序加一个本机网页

假设你正在手动检查一个应用。每测完一项，点一下 **Pass** 或 **Fail**，页面就更新统计。测下一轮时，点 **Clear** 清零。

这一章你会写出这三个按钮。你会先在终端里验证计数规则，再接上浏览器，最后看看同样的写法如何用于一个真正的日志工具。

## 25.1 创建项目

打开终端，进入你平时放项目的目录。先把 `SDK` 设成包含 `bin` 和 `libraries` 的目录。用[第 1 章](/tutorial/ch01-tools)的安装脚本装过 Sprig，可以这样写。

```bash
SDK="$HOME/.sprig/current"
```

如果你手动解压了 v0.11.0-beta.1，改用解压后的目录。例如，解压目录就在当前目录里，可以写 `SDK="$PWD/sprig-v0.11.0-beta.1-jdk"`。

```bash
export PATH="$SDK/bin:$PATH"
sprig version
sprig init tally
cd tally
sprig add ui --path "$SDK/libraries/sprig-ui" --offline
```

`sprig version` 应该显示 `sprig-compiler 0.11.0-beta.1`。最后一条命令给本地库起了个名字 `ui`，你马上就会在 `import` 里用到它。`sprig-ui` 随 SDK 提供，用 `--path` 引用即可。

## 25.2 把计数规则写成函数

新建 `src/tally.spr`。

<<< @/snippets/book/ch25_tally/src/tally.spr

`Tally` 保存两个数。`Action` 列出了用户能做的三件事。`update` 接收旧的计数和这次的动作，返回下一份计数。

注意 `Pass` 分支。`.with(passed=...)` 只改通过数，失败数沿用旧值。`Clear` 用 `Tally()`，两个字段都回到默认值。你以后给 `Action` 加上第四种操作，编译器会指出哪个 `match` 还没处理它。

## 25.3 先在终端里试

新建 `src/check.spr`，模拟先点 **Pass** 再点 **Fail**。用 `sprig run src/check.spr --offline` 运行它。

<<< @/snippets/book/ch25_tally/src/check.spr

```text
Passed 1, failed 1
```

第一个 `assert` 检查原来的计数有没有被改动。第二个检查组合结果。最后一个确认清零后得到的值和起点相等。只要哪一步算错了，你在打开浏览器前就能知道。

## 25.4 接上三个按钮

把 `src/main.spr` 的内容换成下面的程序。

<<< @/snippets/book/ch25_tally/src/main.spr

`ui.heading` 显示当前计数。`ui.row` 把按钮放在同一行。读第一行 `events.button` 时，可以把两个参数读成“在按钮上写 Pass，点它时发出 `Action.Pass`”。

`ui.app` 的两个类型参数分别是状态和消息。标题之后的三个参数告诉它怎样开始、怎样响应操作、怎样画出下一页。`app.start()` 会选一个空闲端口，返回端口号。

```bash
sprig check --offline
sprig run --offline
```

打开终端打印的 `http://127.0.0.1:端口号/`。连点两次 **Pass**，再点一次 **Fail**，你会看到 `Passed 2, failed 1`。点 **Clear** 后两个数都变回 0。回到终端按 Ctrl+C 停止服务。

页面由本机上的 Sprig 程序生成。计数放在内存里，刷新页面会保留当前会话的值，结束程序后就会丢失。同一浏览器里开两个标签页，操作其中一个后，另一个如果提交旧页面，会收到 409。这时重新打开终端打印的首页地址，就能看到最新计数。

## 25.5 看看 Gateboard

现在试一下 SDK 自带的测试日志查看器。在刚才的终端里运行下面几行，连同最外面的圆括号一起复制。这样按 Ctrl+C 停止 Gateboard 后，你还在 `tally` 目录里，可以接着做练习。

```bash
(
  cd "$SDK/examples/gateboard" || exit 1
  sprig resolve --offline && sprig run --offline
)
```

打开打印的地址，点 **Failed**，列表只剩一项，默认展开了失败输出。下图使用应用内标明的示例数据。

![Gateboard 的示例运行，显示 17 项通过、1 项失败和展开的报错](/gateboard.png)

你也可以点 **Open log**，把下面三行粘贴进去，再点弹窗里的 **Open log**。

```log
== Parser == ok (1.2s)
summary: 1 gates/cases passed, 0 failed
wall time: 1.2s with --jobs 1
```

点 **Compare**，把同一段记录里的两个 `1.2s` 都改成 `0.8s` 后粘贴并确认。点 **Slower**，你应该看到 `Parser` 这一项，差值是 `+0.4s`。程序用当前耗时减去上一次的耗时。

想用真实数据，可以导入 Sprig 仓库中 `python3 scripts/test.py` 的输出。并行检查会同时进行，单项耗时的总和往往大于实际经过的时间。只计入通过总数、没有单独计时的检查不会占一行。

打开 [Gateboard 的状态更新函数](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/examples/gateboard/src/model.spr)。排序、搜索、筛选和导入都是消息。它的 `update` 做的事和你的计数器一样。

## 25.6 用同一套规则核对库存和生成页面

这一节用 `main` 分支的源码，前面的计数器和 Gateboard 用 v0.11.0-beta.1 就能跑。按[示例页](/examples)的步骤构建编译器，在 `examples/rowcheck` 里执行 `../../bin/sprig run src/inventory.spr --offline`。

<<< @/../examples/rowcheck/src/inventory.spr

仓库用 `SKU`，盘点表用 `Code`。你把两列指定为同一个货号，再把 `Stock` 和 `Count` 按十进制数比较。`A1` 的 `12` 和 `12.0` 相等。`B2` 少了三件，`C3` 只在盘点表里，所以程序打印 `B2 — Changed` 和 `C3 — Only B`。`filter` 已经知道列表里每一项的类型，可以写 `fn(item)`。

在同一个文件末尾加两行，重新运行并打开终端里打印的网址。这里把刚算好的 `audit` 交给 `sprig-ui` 页面，导入、筛选、备注、导出都由 [`sprig-reconcile`](https://github.com/ColinHouse/Sprig/tree/main/libraries/sprig-reconcile) 处理。

```sprig
let app = rec.app("Inventory", audit)
print("http://127.0.0.1:" + app.start() + "/")
```

用 **Save rules** 保存列名和核对规则。下次导入两份 CSV 时，在 **Saved rules (optional)** 里选这个 JSON。你可以先检查列的对应关系，再应用。要在脚本里复用，读入 `rec.read_plan("rowcheck-rules.json")`，把得到的 `Plan` 传给 `rec.compare`。

## 25.7 第二个文件有错，第一个不用重选

用 `main` 上的 Rowcheck 导入两份 CSV，把第二份文件某一行的最后一格连同前面的逗号一起去掉。表单重新打开时，两份内容都还在。改好第二份就能再提交。

看看[导入表单](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-reconcile/src/forms.spr)里负责回填的几行。

```sprig
let csv = ui.FilePicker(accept=".csv,text/csv,text/plain", placeholder="Choose a CSV or paste it here")
let values = ui.Fields(values=model.upload)
let pair = ui.box([csv.input("a", "File A", values), csv.input("b", "File B", values)], "file-pair")
```

两个输入框共用一套选文件的设置，靠 `"a"` 和 `"b"` 区分各自的内容。用 `fields.get("a")` 取第一份文本，`fields.file_name("a", "file-a.csv")` 取显示名。文件名只用来显示，别把它当本机路径。即便选择器限制了大小，服务端也要用 `bytes.utf8_length(fields.get("a"))` 再检查一次。

校验失败时，[把提交的字段存到模型里](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-reconcile/src/review.spr)，更新 `model.upload`，保留当前的核对结果。选择列的表单也能用同样的办法。`values.select("key_a", "Key for A", columns)` 会恢复上次提交的列名，使用前要检查文件里确实有这一列。

## 本章小结

- 先写 `update` 和验证它的程序，再把按钮连到消息上。
- 用 `.with(...)` 保留其他字段，用构造器恢复默认值。
- `sprig-ui` 适合在本机查看数据。它只监听回环地址，最多保留八个会话。

## 动手练习

给计数器加一个 **Undo pass** 按钮。先在 `Action` 中加一个分支，运行 `sprig check` 看编译器指向哪里。再写处理逻辑，保证通过数不会减成负数。最后在 `src/check.spr` 验证两件事，零次通过时撤销仍然为零，已有的失败数也不变。

::: details 参考答案
只加 `UndoPass` 时，`sprig check` 会在 `update` 的 `match` 上报 `SPR-MATCH-NONEXHAUSTIVE`。在 `src/tally.spr` 里补齐带加号的行。复制时去掉行首的 `+`。

```diff
     Fail
     Clear
+    UndoPass

         case Action.Clear:
             return Tally()
+        case Action.UndoPass:
+            if state.passed == 0:
+                return state
+            return state.with(passed=state.passed - 1)
```

在 `src/main.spr` 的 **Clear** 按钮前插入 `events.button("Undo pass", tally.Action.UndoPass),`。末尾的逗号把两个按钮分开。

在 `src/check.spr` 末尾加两条断言，再执行 `sprig run src/check.spr --offline`。第二条用到的 `two` 已经有一次通过和一次失败，撤销后应该只剩一次失败。

```diff
+assert(tally.update(start, tally.Action.UndoPass) == start)
+assert(tally.update(two, tally.Action.UndoPass) == tally.Tally(failed=1))
```
:::

上一章是[综合项目：记账](/tutorial/ch24-project-ledger)。写自己的项目时，可以随时查[标准库](/en/reference/projects/standard-library)和[错误码](/tutorial/appendix-b-error-codes)。
