# 19. 测试

改一行代码，手动跑一遍程序，用眼睛看输出对不对——三轮以后人就会烦，烦躁就会漏看。测试把"我期望它这样"写成程序，让机器每次替你核对。第 18 章见过 `tests/` 目录，这一章把它讲全。

这一章你会学到：

- `@std/test` 的四件工具：`check`、`check_error`、`equal_*` 和 `finish`；
- 一个测试就是普通程序，正常结束就算通过；
- 用 `sprig test` 运行整个测试目录，用 `--filter` 按路径筛选，用 `--jobs` 并行运行独立的测试；
- `tests/compile_fail/` 给"编译器应该拒绝这种写法"写测试；
- 为什么测试导入做事的模块，永远不要导入 `main.spr`。

## 19.1 一个测试就是一个程序

先看最小的测试文件，用 `sprig run` 直接运行就能看到每项检查的结果：

<<< @/snippets/book/ch19_checks.spr

```text
ok parses a number
ok rejects
ok rejects text
3 passed, 0 failed
```

逐行读：

- `import "@std/test.spr" as testing`：测试工具在标准库模块 `@std/test.spr` 里，和平常一样起别名导入。
- `testing.check("parses a number", fn() => ...)`：注册并立即运行一项检查。第一个参数是这项检查的名字；第二个参数是一个函数，里面的代码正常返回就算通过。
- `testing.equal_int(parse_count("42"), 42, "parse")`：比较两个整数，不相等就抛出 `Error`，消息里写明两边是什么。`check` 接住这个错误，打印失败原因。
- `testing.check_error("rejects", fn() => parse_count("abc"))`：反过来断言"这段代码**应该**失败"。`parse_count("abc")` 抛了 `Error`，所以这条检查通过。
- `testing.finish()`：打印 `N passed, N failed`，有失败时以退出码 1 结束程序，让 `sprig test` 知道你失败了。忘了写它，失败的检查照样让这个文件失败，只是看不到这行统计。
- 输出里每条通过的检查打印一行 `ok 名字`，最后是总数。

里面的 `parse_count` 是"被测代码"：把文本转成整数，转不了就 `throw`。`toIntOrNull()` 第 4 章讲过：返回 `Int?`，`null` 表示这段文本不是整数。

### 失败长什么样

`equal` 失败时抛出的 `Error` 带着两个值。可以像普通错误一样接住，看看它到底写了什么：

<<< @/snippets/book/ch19_failure.spr

```text
greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
sum: expected 4, got 3
```

第二行指出第一个不同的字符。两个问候语都以 `H` 开头，接下来一个是 `i`，另一个是 `e`。行和列都从 1 开始数。比较列表或映射时，`equal` 会给你下标或键，比如 `[1][0]` 或 `["title"]`。如果 `assert(price + tax == total)` 失败，你会看到 `price + tax` 和 `total` 各自的值。两边各算一次。

消息的格式是 `说明: expected 期望值, got 实际值`。`equal_text` 会把两边都加上引号、把换行和制表符转义，所以行尾多了个空格、Windows 的 `\r\n` 和 Unix 的 `\n` 这类看不见的差别也能一眼认出来。`equal_int`、`equal_bool`、`equal_text` 和 `equal`（任何支持 `==` 的值，包括列表和映射）是一个系列，用法相同。

不接住的话，失败会打印出来并让程序退出：

```text
$ sprig test --filter failing
FAIL failing.spr
ok two plus two
FAIL greeting: greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
1 passed, 1 failed
  Program exited with status 1

0 passed, 1 failed
```

第一项检查通过了。第二项期望得到 `"Hi, Ada!"`，实际得到 `"Hello, Ada!"`。这里有两层统计。

- `FAIL failing.spr`：这个测试文件没有通过；
- `ok two plus two`：第一条检查通过；
- `FAIL greeting: ...`：第二条检查失败，`greeting` 是传给 `equal_text` 的说明，后面是两个值；
- `1 passed, 1 failed`：测试文件自己的统计，来自 `finish()`；
- `Program exited with status 1`：文件以失败状态退出；
- 最后一行 `0 passed, 1 failed` 是 `sprig test` 对所有测试文件的统计：一个文件，零个通过。

`check` 失败不会中断后面的检查——这两条检查都跑了。这正是 `check` 的意义：一次运行里把你写下的检查全试一遍，而不是遇到第一个错误就停。

## 19.2 项目里的测试：sprig test

在空目录里创建 `greeter` 项目。先写一个测试文件，后面再加两个。以下命令适用于 Bash 和 Zsh。

```bash
sprig init greeter
cd greeter
sprig resolve
mkdir -p tests/compile_fail
```

先准备三个文件。

新建 `src/app.spr`。这个模块只定义函数，供主程序和测试调用。

<<< @/snippets/book/ch19_testing/src/app.spr

把 `src/main.spr` 换成下面的代码，读取参数后调用 `app.run`。

<<< @/snippets/book/ch19_testing/src/main.spr

新建 `tests/app_test.spr`。它直接调用 `app.spr` 里的函数。在 `greeter` 目录执行 `sprig run tests/app_test.spr`，就能看到每一项检查的输出。

<<< @/snippets/book/ch19_testing/tests/app_test.spr

```text
ok greets
usage: greet NAME
ok needs a name
2 passed, 0 failed
```

`usage: greet NAME` 是 `app.run([])` 收到空参数列表时打印的。现在运行 `sprig test`。它按文件统计，两个检查都在同一个文件里，所以下面只显示一项通过。

```text
$ sprig test
PASS app_test.spr

1 passed, 0 failed
```

- `sprig test` 会找出 `tests/` 及其子目录下的 `.spr` 文件，默认逐个处理。
- 每个普通测试在独立的 JVM 里运行，正常结束就算通过。`tests/compile_fail/` 里的程序只检查编译错误，见 19.4。
- `sprig test --filter app` 只跑路径里包含 `app` 的文件：

```text
$ sprig test --filter app
PASS app_test.spr

1 passed, 0 failed
```

如果各文件互不依赖，用 `sprig test --jobs 4` 可以同时跑最多四个文件。结果仍按路径排序。测试共用项目目录，如果都要写同一个文件，就保持默认的逐个运行方式。

使用 v0.11.0-beta.1 的话，多个测试文件用到 Java 泛型时，先保留默认的 `sprig test`。并行检查偶尔会把 `@std/jvm.spr` 中正确的返回值报成 `SPR-TYPE-RETURN`。如果串行也报错，请核对报错位置和实际类型。

`--filter` 匹配的是**文件名或路径**，不是检查名：`--filter greets` 不会因为检查名叫 `greets` 而跑任何文件。`sprig test --json` 输出机器可读的结果，给以后要用的工具；`sprig test` 和项目里的其他命令一样，需要一份最新的 `sprig.lock`（先 `sprig resolve`）。

### 每个测试文件的临时目录

新建 `tests/tempdir.spr`。每个测试文件都可以通过 `testing.temp_dir()` 拿到自己的临时目录。下面的检查在里面写一个文件，读回来比较，测试结束后由 `sprig test` 清理。

<<< @/snippets/book/ch19_testing/tests/tempdir.spr

运行 `sprig test --filter tempdir`，你会看到 `PASS tempdir.spr`。单独用 `sprig run` 运行它会失败，因为没有测试运行器提供的临时目录。

## 19.3 故意写错：测试导入 main.spr

试着在 `tests/wrong_way.spr` 里只写一行。

```sprig
import "../src/main.spr" as main
```

会发生什么？回忆 18.1：导入一个模块会执行它的顶层语句。`main.spr` 的顶层语句就是整个程序——它读参数、跑 `app.run`、调用 `process.exit`。于是测试还没开始，程序先执行了一遍：

```text
$ sprig test --filter wrong_way
FAIL wrong_way.spr
usage: greet NAME
  Program exited with status 2

0 passed, 1 failed
```

读法：`main.spr` 拿到空的参数列表，打印 `usage: greet NAME`，返回 2；`process.exit(2)` 直接把进程结束掉。测试文件里写的检查一项都没跑（连 `ok never runs` 都没有），`sprig test` 只看到进程以状态 2 退出，算这个文件失败。如果程序恰好以 0 退出，`sprig test` 甚至可能显示通过——检查其实从未运行。

把 `tests/wrong_way.spr` 移出 `tests/`，再继续下一节。保留现在的分工，`main.spr` 处理参数，`app.spr` 定义函数，测试和入口都导入 `app.spr`。

## 19.4 给"应该编译不过"写测试

有些保证不是关于运行时行为，而是关于编译器：比如"把 `null` 赋给 `Int` 必须被拒绝"。这类文件放在 `tests/compile_fail/`，每个配一个同名的 `.expect.toml`，列出预期的错误码。

`tests/compile_fail/not_int.spr`：

<<< @/snippets/book/ch19_testing/tests/compile_fail/not_int.spr

```text
SPR-TYPE-NULL [TYPE] main.spr:2:14: null is not assignable to Int (initializer); use Int? (expected Int, actual null)
```

`tests/compile_fail/not_int.expect.toml`：

```toml
codes = ["SPR-TYPE-NULL"]
```

在 `.expect.toml` 里写预期的错误码就够了。现在再跑一次 `sprig test`。第二个文件通过，说明编译器按预期拒绝了那段代码。你也可以试试 `sprig test --jobs 4`，这三个文件彼此独立。

```text
$ sprig test
PASS app_test.spr
PASS compile_fail/not_int.spr
PASS tempdir.spr

3 passed, 0 failed
```

如果哪天有人放松了编译器，这行检查会变成 `FAIL`——这就是这类测试的价值。

## 19.5 让测试找反例

> 这一节用的是主分支上的编译器。已发布的 v0.11.0-beta.1 还不支持这些写法。

一张 15 元的券用在 10 元的订单上，顾客应该付 0 元。把这段函数放在 `src/prices.spr`。

<<< @/snippets/book/ch19_testing/src/prices.spr

`requires` 约束调用方，价格和券面额都不能是负数。`ensures` 约束函数，返回值 `result` 必须落在 0 和原价之间。函数正常返回时才检查后两条，检查前会先执行完 `finally`。

这两条保证里还缺了什么？如果只写 `return 0`，每笔订单都免费，检查照样通过。所以还要在 `tests/price_test.spr` 里写下你知道的正确答案。

<<< @/snippets/book/ch19_testing/tests/price_test.spr

```text
7
0
```

`each_pair` 把每个价格和每个券面额配一次。现在试试另一种错误，临时把函数最后一行改成 `return price - amount`。在已经运行过 `sprig resolve` 的项目里执行下面的命令。

```sh
sprig test --contracts src/prices.spr --seed 7 --samples 128
sprig test --contracts src/prices.spr --seed 7 --replay 2 --save tests/coupon.spr
```

第一条命令替你试输入。编号从 0 开始，第 2 号样本是 `discount(0, 1)`，结果是 −1。第二条命令单独重放它，尝试缩小反例，并把它写成普通测试。修好函数，再跑 `sprig test`。即使后来有人删掉了那条 `ensures`，保存下来的测试仍会检查它。`--save` 只写新文件。

改代码时，试试 `sprig test --contracts src/prices.spr --against HEAD --json`。它读取本地 Git 里的旧规则，在当前实现上检查。看看 `contractChanges`，确认删掉或放宽的条件符合你的本意。

只对可信、可以重复调用的代码自动取样。模块的顶层语句也会运行。一次搜索只覆盖它实际试过的输入。正常运行和打包后都会检查契约，违约会终止调用。只有测试报告会附上有限的参数和返回值预览。

## 19.6 检查所有可能的价格

```sh
sprig prove src/prices.spr --filter discount
```

这一节用主分支上的编译器。先看 `sprig capabilities --json` 里的 `features.contractProofs` 是否为 `true`。

把第 19.5 节的函数改回最初的写法，运行上面的命令。为什么会看到 `proved`？券比原价大时，实付为零。否则券面额介于零和原价之间，相减不会超出 64 位有符号整数的范围，实付也落在约定的区间里。这两种情况覆盖了符合两条 `requires` 的所有输入。

现在只让 100 到 200 元的券生效，金额单位用分。把 `src/prices.spr` 换成下面的版本。

<<< @/snippets/book/ch19_testing/src/voucher.spr

```sh
sprig test --contracts src/prices.spr --seed 7 --samples 128
sprig prove src/prices.spr --save tests/voucher.spr
sprig test tests/voucher.spr
```

当前版本用种子 7 抽样时会漏掉这个错误。第二条命令会报 `counterexample`。比如原价 0 分，券面额 10000 分，实付竟然是 −10000 分。第三条命令会在 JVM 上复现这次违约。保留券面额范围检查，把最后一行改回第 19.5 节的写法，再跑一次测试。

如果已经用 Git 提交过原来的规则，试试 `sprig prove src/prices.spr --against HEAD --json`。把 `price >= 0` 改成 `price > 0` 再运行一次。旧版允许原价为零，基线检查会找出刚被你挡在门外的调用。删掉一条保证时，它也会用旧保证检查当前实现。

`proved` 只覆盖模型里写明的规则。别忘了，每笔订单都免费也能通过这两条检查，所以还要保留 `discount(10, 3) == 7` 这样的例子。看到 `vacuous` 时，检查前提是否互相矛盾。遇到暂不支持的操作、无法判断或超时，命令也会失败。把读文件等操作放在计算函数外面，用 `sprig help prove` 查看支持的范围。

## 本章小结

- 测试是普通程序：`check`/`check_error` 注册检查，`equal_int`、`equal_bool`、`equal_text`、`equal` 做比较，`finish()` 打总数并决定退出码。
- 通过时 `sprig run` 打印 `ok 名字` 和总计；`sprig test` 只打印每个文件的 `PASS`/`FAIL`。
- `--filter` 按文件路径筛选；测试需要最新的 `sprig.lock`。
- `testing.temp_dir()` 是测试专用的临时目录，只在 `sprig test` 里可用。
- 测试导入做事的模块，不导入 `main.spr`。
- `tests/compile_fail/` 加 `.expect.toml`：把"编译器应该拒绝"也变成测试。

## 动手练习

### 练习 1：写第一条通过的检查

写一个测试文件：函数 `double(x)` 返回 `x * 2`，用 `check` 和 `equal_int` 验证 `double(3)` 是 `6`，最后 `finish()`。

提示：三点都要有——导入、检查、`finish()`；不写 `finish()` 就看不到统计（有检查失败时文件仍然算失败）。

::: details 参考答案

<<< @/snippets/book/ch19_ex1.spr

```text
ok doubles 3
1 passed, 0 failed
```

:::

### 练习 2：断言"这种情况必须失败"

给函数 `parse_count(text)` 写一条 `check_error`：输入空字符串时它必须抛错。

提示：`check_error` 的函数体返回什么都可以，只要抛出 `Error` 就算通过。

::: details 参考答案

<<< @/snippets/book/ch19_ex2.spr

```text
ok rejects empty
1 passed, 0 failed
```

:::

### 练习 3：读懂失败消息

调用 `testing.equal_text(greet("Ada"), "Hi, Ada!", "greeting")`，其中 `greet` 返回 `"Hello, Ada!"`。用 `try`/`catch` 接住它，打印 `problem.message`，看看消息里怎么区分期望值和实际值。

提示：消息格式是 `说明: expected 期望, got 实际`。

::: details 参考答案

<<< @/snippets/book/ch19_ex3.spr

```text
greeting: expected "Hi, Ada!", got "Hello, Ada!"
  at line 1, column 2
```

:::

下一章：[标准库实用篇](/tutorial/ch20-stdlib)。
