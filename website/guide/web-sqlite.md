# Web 与 SQLite

想看两个程序怎么通信，试试下面的进度通知。想跑一个完整项目，SDK 里的 `examples/ledger` 用 HTTP 接收请求，用 SQLite 保存账目。

解压 SDK，在它的根目录打开终端。`examples/` 下的项目使用同一个 SDK 里的库。

## 用 Sprig 写本地界面

```bash
cd examples/gateboard
../../bin/sprig resolve --offline
../../bin/sprig run
```

打开终端打印的地址。点 **Failed** 只看失败项，展开一行就能复制报错。**Open log** 可以选文件，也可以直接粘贴 `python3 scripts/test.py` 的输出。用 **Compare** 打开上一次的日志，点 **Slower** 就能看哪些检查变慢了。

Gateboard 使用 SDK 自带的 [sprig-ui](https://github.com/ColinHouse/Sprig/tree/v0.11.0-beta.1/libraries/sprig-ui)。跟着[第 25 章](/tutorial/ch25-local-ui)写一个计数器，就能看到按钮如何发送消息、`update` 如何更新界面。按 Ctrl+C 停掉 Gateboard，回到 SDK 根目录。

## 跑起记账后端

`examples/ledger` 包含记账接口、SQLite 存储和自动生成的接口文档。从 SDK 根目录运行下面三条 Sprig 命令。

```bash
cd examples/ledger
../../bin/sprig resolve
../../bin/sprig check --offline
../../bin/sprig run --offline -- ledger.sqlite 8080
```

看到 `LEDGER_READY 8080`，服务就启动好了。打开 `http://localhost:8080/docs` 可以在 Swagger UI 里试接口，`/openapi.json` 是机器可读的接口描述。Swagger 页面要从 CDN 加载资源，所以需要联网；后端本身只监听本机地址，依赖解析并缓存好以后完全可以离线运行。按 Ctrl+C 停止。

在 VS Code 里，这种一直运行的程序要用 **Sprig: Run in Terminal** 来运行。

| 方法 | 路径 | 作用 |
|---|---|---|
| GET、POST | `/api/accounts` | 列出、新建账户 |
| GET、POST | `/api/categories` | 列出、新建分类 |
| GET、POST | `/api/transactions` | 列出、新建交易 |
| DELETE | `/api/transactions/{id}` | 删除一笔交易，删除成功返回 204，不存在返回 404 |
| GET | `/api/statistics/monthly?month=2026-09` | 某个月的交易笔数和收支统计 |

金额用整数表示，单位是最小的货币单位（比如「分」），可以是负数。请求字段、存储和校验规则见 [ledger 的 README（英文）](https://github.com/ColinHouse/Sprig/blob/main/examples/ledger/README.md)。

## 处理函数就是普通的 Sprig 函数

每个路由的处理函数，类型都是 `fn(web.Request) -> web.Response throws Error`，规则只有一条：想让客户端看到的回答，不管是 404，还是说明哪个字段不对的 400，都用你返回的 `Response` 表达；没处理的错误就让它抛出去，交给服务器回答。下面这几段摘自 `examples/mini_web/src/main.spr`：

```sprig
import "@web/web.spr" as web

let app = web.App(title="Mini Web", cors_origin="http://localhost:5173")

func root(req: web.Request) -> web.Response:
    return web.text("Hello, Sprig!", 200).with_header("X-Sprig", "mini-web")

func hello(req: web.Request) -> web.Response:
    let name = req.path_param("name")
    let greeting = req.query("greeting")
    if name != null:
        if greeting != null:
            return web.text(greeting + ", " + name + "!", 200)
        return web.text("Hello, " + name + "!", 200)
    return web.text("Missing name", 400)

func echo(req: web.Request) -> web.Response throws Error:
    return web.json_response(req.json(), 200)

app.get("/", fn(req: web.Request) => root(req))
```

- 用 `app.get`、`app.post`、`app.put`、`app.patch`、`app.delete` 注册处理函数。`app.run(port)` 只监听本机 127.0.0.1；要让别的机器或容器外部访问，用 `app.run_on("0.0.0.0", port)`（没有 TLS，需要的话前面放一个反向代理）。如果还想生成接口文档，就用 `app.route` 传一个 `web.Route`，在里面写明摘要，以及参数、请求和响应的结构。没有装饰器，也没有 Java 注解。
- 响应用模块函数来构造：`web.text(内容, 状态码)` 和 `web.json_response(值, 状态码)`。没有 `Response.text` 这种静态方法的写法。
- `req.path_param`、`req.query`、`req.header` 都返回 `String?`，所以「没有这个参数」和「参数是空字符串」能区分开。
- `req.body` 是 UTF-8 文本，`req.json()` 把请求体解析成 JSON 值。要在 JSON 里找字段，用 `json.find_member`，它能区分键不存在、值是 JSON 的 `null`，以及要查的不是对象这几种情况，见[语言速查](/guide/language-tour)。
- 请求体最大 1 MiB。超过的请求返回 413：服务器不会把它留在内存里，你的处理函数也不会被调用。要接收更大的请求体，创建应用时写明：`web.App(title="Uploads", max_body_bytes=8 * 1048576)`。
- 请求体不是合法的 JSON 时，`req.json()` 会抛出 `Error`；`web.json_response` 遇到写不成 JSON 的值，也会抛出 `Error`。客户端只需要知道“请求不对”时，就像上面的 `echo` 一样声明 `throws Error`，让它抛出去；要告诉对方具体哪里不对，就自己返回一个 400 的 `Response`。不要只为了返回一个笼统的 400 或 500 去捕获错误，服务器会做这件事。
- 请求格式不对时返回 400（`req.json()` 解析失败、处理函数又把错误抛了出去，也是 400），找不到路由时返回 404，处理函数抛出的其他错误，返回一个受控的 500。

用浏览器提交普通表单时，`req.form()` 读取 URL 编码的表单字段。同名字段取第一个，和网址里的查询参数分开。接收二进制文件时，在 `web.Route` 上设 `binary_body=true`，然后用 `req.body_bytes()` 取出 `Bytes`。同样的大小限制仍然生效。

## 让客户端逐条收到进度

打开一个新终端，找一个存放自己项目的目录。下面用两个程序试试服务器发送事件（SSE）。`sprig add` 第一次下载依赖需要联网。

```sh
sprig init events
cd events
sprig add web
sprig add http
```

把发送端保存成 `src/server.spr`。每次 `send` 都会立即发出一条消息。端口写 `0`，让系统选一个空闲端口。

<<< @/snippets/guide/events/src/server.spr

运行 `sprig run src/server.spr`。复制终端里打印的完整网址，保留末尾的 `/events`。发送端保持运行。在第二个终端进入同一个项目，把接收端保存成 `src/client.spr`。

<<< @/snippets/guide/events/src/client.spr

把示例中的网址换成你复制的地址。

```sh
sprig run src/client.spr -- http://127.0.0.1:8080/events
```

```text
Started
Finished
200
```

第一条消息让回调返回 `http.Next.More`。收到 `Finished` 后，`http.Next.Stop` 结束读取，程序打印响应的状态码。把条件里的 `"Finished"` 改成 `"Started"`，再跑一次客户端，你会少看到一行。客户端不会自动重连。试完后，在第一个终端按 Ctrl+C。

## 接口文档

OpenAPI 文档来自你明确写出的 `Schema`、`FieldSchema`、`QueryParameter` 这些值，库不会去反射任意的类。这些描述只是文档，请求里的值仍然要在处理函数里自己校验。注册路由时，重复的查询参数和互相冲突的路径模板会直接报错。

`web.App` 的 `serve_docs=false` 会关闭 `/docs` 和 `/openapi.json`。在装了 `web` 的项目里，运行 `sprig api @web/web.spr --json` 查看公开接口。更多细节见 [sprig-web 使用说明](https://github.com/ColinHouse/Sprig/blob/v0.11.0-beta.1/libraries/sprig-web/README.md)。

## SQL 写在明处

SQLite 库通过 Maven 拿到固定版本的 `org.xerial:sqlite-jdbc:3.46.1.0`，具体文件记录在锁文件里。

在刚才的 `events` 项目里运行 `sprig add sqlite`。把下面的代码保存成 `src/blob.spr`。

```sprig
import "@sqlite/sqlite.spr" as sqlite
import "@std/bytes.spr" as bytes

let db = sqlite.open("parcels.sqlite")
let sql = "SELECT ? AS content"
print(db.check(sql))
let data = bytes.from_hex("00ff")
let rows = db.query(sql, [sqlite.blob(data)])
print(bytes.to_hex(rows.blob(0, "content")))
```

运行 `sprig run src/blob.spr`。`check` 只准备语句，返回参数位数 `1`。`query` 真正执行查询，读回来的十六进制是 `00ff`。这里没有把字节当成文本解码。

- SQL 由你写，外部传进来的值放在 `?` 对应的参数里。可以用 `sqlite.int(id)`、`sqlite.text(name)`、`sqlite.bool(done)`、`sqlite.blob(data)` 或 `sqlite.Parameter.Null`。空 BLOB 的长度为 0，和 SQL 的 `NULL` 有区别。
- 每个 SQL 字符串只能写一条语句。末尾带分号或注释没关系；多写一条会直接报错，不会被悄悄跳过。有多条语句的脚本，写成迁移文件。
- 查询返回的是带类型的结果快照，已经和数据库连接断开。连接、语句和结果集用完都会关闭。单次查询的结果最多 10,000 行，超过会报错；结果会整个读进内存。
- `Database.batch` 在一个事务里执行一组语句，任何一条失败就全部回滚。查询（包括 `INSERT ... RETURNING`）失败时，它写进去的数据也会回滚。
- `sqlite.transaction(database, callback)` 支持“读取、检查、写入”：回调接收 `Transaction`，它的 `query` 和 `execute` 共用一个连接，能看到前面尚未提交的写入。成功后提交并返回回调结果；回调抛出 `Error` 或 SQL 操作失败会回滚，保留 JDBC 原因和原始错误。即使回调捕获 SQL 操作的错误，也不会提交。
- 事务只在同步回调内部、同一线程上有效；回调结束后使用会抛出 `Error`。不支持嵌套事务和保存点。回调里始终使用传入的 `Transaction`：直接调用数据库本身的方法（`database.query`、`execute`、`batch`）会立刻抛出 `Error`，因为那会另开一个连接，看不到事务里还没提交的写入。回调没有返回值时，用 `sqlite.transaction_run(database, callback)`。已脱离连接的 `Rows` 可以返回并继续读取。
- 不能自行执行 `BEGIN`、`COMMIT` 等事务控制语句；提交、回滚和资源关闭由库管理。可运行的例子见[账户转账](https://github.com/ColinHouse/Sprig/blob/main/examples/sqlite/src/transfer.spr)。
- 查询结果里含有 REAL 值，整个查询会报错。存金额时可以像账本一样用整数表示分。这里没有 Decimal 参数，只支持普通数据库文件，`:memory:` 不可用。

### 数据库迁移（实验性）

导入 `@sqlite/migrations.spr`，然后调用 `Migrations(database=database, directory="migrations").apply()`：

- 迁移文件命名为 `NNN_description.sql`，开头的三位编号不能重复。
- 文件按文件名顺序执行，执行过的文件名记在 `sprig_schema_migrations` 表里。执行任何文件之前，`apply()` 会先拿整个目录和这张表核对：文件名不合规、编号重复，或者已经执行过的文件排在还没执行的文件后面，都会直接报错，一个文件也不执行。
- 每个文件里的 SQL 和它的执行记录在同一个事务里提交。失败就一起回滚，修好以后可以再次执行。
- 已经执行过的文件不要再改：目前不会计算文件内容的校验值，改了也发现不了。迁移目录被当作可信的项目代码。

完整的例子见 [`examples/sqlite_migrations`](https://github.com/ColinHouse/Sprig/tree/main/examples/sqlite_migrations)，所有接口见 [`libraries/sprig-sqlite/README.md`（英文）](https://github.com/ColinHouse/Sprig/blob/main/libraries/sprig-sqlite/README.md)。

## 限制

账本示例供单人本地使用。它不做身份验证，也没有连接池。请求体和查询结果要能放进内存。类型检查能检查参数类型，账户余额能不能透支要由你写规则。

## 怎么验证的

仓库里的测试会启动真正的本机 HTTP 服务，用临时的 SQLite 文件读写，检查重启之后数据还在不在，并核对 OpenAPI 文档的结构：

```bash
python3 tests/callables/check_callables.py
python3 tests/web/check_web.py
python3 tests/sqlite/check_sqlite.py
./scripts/verify.sh
```

开发过程的记录在 `docs/history/milestones/WEB_SQLITE_ENGINEERING_REPORT.md`。想写由多个文件组成、带选项解析的命令行工具，可以参考 [`examples/json_select`](https://github.com/ColinHouse/Sprig/tree/main/examples/json_select)。
