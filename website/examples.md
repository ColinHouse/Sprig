# 示例程序

做完[入门教程](/tutorial/)以后，可以看看这些更完整的程序。它们都放在仓库的 `examples/` 目录里，每个目录的 README 都写了怎么运行、用到了哪些依赖，以及还有哪些限制。

## 核对两份 CSV

![Rowcheck 把订单和收款记录并排显示，第一笔相差 10 美元](/rowcheck.png)

用 `main` 分支的源码，从仓库根目录运行下面的命令。v0.11.0-beta.1 的下载包里还没有 Rowcheck。第一次解析依赖需要联网。

```sh
python3 scripts/build.py
cd examples/rowcheck
../../bin/sprig resolve
../../bin/sprig run --offline
```

打开终端里打印的本机地址。订单 `ORD-1048` 的金额是 `128.00`，实际收款是 `118.00`。填一条备注，点 **Mark reviewed**，再打开 `ORD-1051`，看同一个订单号下的两条订单。点 **Export CSV** 保存全部原始记录和审核进度。

用自己的表时，点 **Import CSVs**，选两份带表头的 UTF-8 文件。点 **Choose columns**，分别选出能标识一行的列，再把要比较的列配起来。也可以只用[十几行 Sprig 核对库存](/tutorial/ch25-local-ui)。[Rowcheck 源码和操作说明](https://github.com/ColinHouse/Sprig/tree/main/examples/rowcheck)里写了怎么恢复进度。

应用设置后，点 **Save rules** 保存规则。下周换两份新表时，可以在 **Import CSVs** 里一并选这个 JSON。也可以在 `examples/rowcheck` 目录直接核对。

```sh
../../bin/sprig run --offline -- --check rowcheck-rules.json orders.csv payouts.csv
```

命令会输出键的总数和有差异的键数。退出码 `0` 表示结果一致，`1` 表示有差异，`2` 表示参数、规则或输入文件有误。规则文件保留列名和比较方式，不含数据行和备注。

## 比较两次测试

![Gateboard 的样例数据中有 17 项通过，1 项失败](/gateboard.png)

在 SDK 根目录打开终端，运行下面的命令。打开终端里打印的网址，点 **Failed** 找到失败项，再点开这一行看测试输出。页面上有样例数据标记。

```sh
cd examples/gateboard
../../bin/sprig resolve --offline
../../bin/sprig run
```

手边有 `python3 scripts/test.py` 的日志时，用 **Open log** 载入这次的输出，**Compare** 载入上次的输出。想看实现可以读 [Gateboard 源码](https://github.com/ColinHouse/Sprig/tree/v0.11.0-beta.1/examples/gateboard)，或者从[第 25 章](/tutorial/ch25-local-ui)学起。

## 其他本地工具

- [Task Tracker](https://github.com/ColinHouse/Sprig/tree/main/examples/task-tracker)：命令行任务清单，数据存在本地的 JSON 文件里。演示文件读写、带类型的数据模型，以及用 `@std/json_codec` 读取 JSON 字段，不需要联网。
- [json_select](https://github.com/ColinHouse/Sprig/tree/main/examples/json_select)：从 JSON 里挑选字段的命令行工具，由多个文件组成，用 `sprig-cli` 库解析命令行选项。
- [tasks](https://github.com/ColinHouse/Sprig/tree/main/examples/tasks)：带子命令的命令行待办清单，数据存在 JSON 文件里（`sprig-cli`、`@std/json_codec`）。
- [csv](https://github.com/ColinHouse/Sprig/tree/main/examples/csv)：用 `sprig-csv` 写出再读回一个 UTF-8 的 CSV 文件，单元格里有逗号、换行和非 ASCII 文字，按表头读取各列。这个库从 v0.9.0-beta.1 起随 SDK 提供。
- [config_summary](https://github.com/ColinHouse/Sprig/tree/main/examples/config_summary)：读取一个小的 JSON 配置文件，输出格式固定的摘要；输入有误时会给出清楚的错误信息。
- [blog](https://github.com/ColinHouse/Sprig/tree/main/examples/blog)：静态博客生成器，把带 front matter 的文章生成 HTML 页面和索引，输入有误时返回对应的退出码（`@std/files`、`@std/text`、`@std/lists`）。
- [agent_tools](https://github.com/ColinHouse/Sprig/tree/main/examples/agent_tools)：三个用 Sprig 写的小工具，读取编译器输出的 JSON，用来查询 Java 和 Sprig API、汇总错误信息、比较 API 的差异。

## 用到 Java 库的应用

- [application_foundation](https://github.com/ColinHouse/Sprig/tree/main/examples/application_foundation)：HTTP、JSON 编解码、UTC 时间和文件处理。
- [sqlite](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite) 和 [sqlite_migrations](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite_migrations)：通过 Maven 使用 JDBC，演示事务、数据持久化和数据库迁移。
- [parallel_words](https://github.com/ColinHouse/Sprig/tree/main/examples/parallel_words)：用 `@std/concurrent` 并行统计词数，作用域、任务、线程池、通道、计数器和锁各用一次，见[并发](/guide/concurrency)。
- [crawler](https://github.com/ColinHouse/Sprig/tree/main/examples/crawler)：在本地页面上并发抓取，用到作用域、任务、通道、计数器和锁（`@std/concurrent`）。
- [ledger](https://github.com/ColinHouse/Sprig/tree/main/examples/ledger)：精简的记账 HTTP 后端，重启后数据还在。详见 [Web 与 SQLite](/guide/web-sqlite)。
- [todo](https://github.com/ColinHouse/Sprig/tree/main/examples/todo)：数据存在 SQLite 里、通过小型 HTTP 接口访问的待办清单（`sprig-sqlite`、`sprig-web`）；它的测试通过 HTTP 驱动真正运行的服务。
- [mini_web](https://github.com/ColinHouse/Sprig/tree/main/examples/mini_web)：带类型的路由、JSON 和 OpenAPI 文档。

第三方 Java 库照常用 Maven 坐标加进项目，由锁文件固定版本，见[项目](/guide/projects)和 [JVM 互操作](/guide/jvm-interop)。Sprig 自己维护的库都在 [`libraries/`](https://github.com/ColinHouse/Sprig/tree/main/libraries) 目录里。

## 更大一些的程序

- [repository_audit](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/repository_audit)：遍历一个代码仓库，生成 JSON 报告。
- [maven_slug](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/maven_slug)：锁定一个 Maven 库，查询它的 API，离线时复用缓存。
- [source_analyzer](https://github.com/ColinHouse/Sprig/tree/main/examples/showcases/source_analyzer)：用 Sprig 写的源码分析工具，遍历语法树，列出函数、变量和引用。它只覆盖语言的一部分，不是完整的编译器 API。
- [test_runner](https://github.com/ColinHouse/Sprig/tree/main/examples/test_runner)：在普通的 Sprig 项目里写各种测试，包括运行时测试、表格式测试、临时文件、子进程，以及预期会编译失败的测试。

另外，[Fabric 模组](/guide/fabric)是一个单独的案例：在 Minecraft 模组里用 Sprig 写逻辑，Gradle 和 Loom 负责构建，Java 那边只保留很薄的一层接口。

这些示例只覆盖了测试过的场景，不代表所有库 API 或者生产环境的负载都能支持。
