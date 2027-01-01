# Implemented quick reference (main, after v0.11.0-beta.1)

`sprig help <topic> --json` is the versioned machine-readable reference.
`sprig capabilities --json` is the implemented feature inventory. This page
shows a few valid forms; it does not override those commands or the numeric
contract in [numeric semantics](numeric-semantics.md).

```sprig
func add(a: Int, b: Int) -> Int:
    return a + b

class Hero:
    let name: String
    var health: Int = 100

class Pair(first: Int, second: Int)  # one line: let fields only, same class otherwise

class Greeter:  # a contract: methods without bodies; classes conform to it
    func greet(name: String) -> String

class Bot:
    func greet(name: String) -> String:
        return "hi " + name

conform Bot to Greeter  # Bot has every Greeter method, so a Bot goes where a Greeter is expected
# a closed set of types is a variant; an open set is a contract (never generic, never a
# requires bound, no default methods: each rejection names the alternative)

let hero = Hero(name="Ada")
hero.health += 1
let label = "health " + hero.health  # + joins text with any non-null value
let mood = if hero.health > 50:  # if chooses a value; else is required
    "fine"
else:
    "hurt"

variant Expr:
    Literal(value: Int)
    Add(left: Expr, right: Expr)

func eval(expr: Expr) -> Int:
    match expr:
        case Expr.Literal as node:
            return node.value
        case Expr.Add as node:
            return eval(node.left) + eval(node.right)

print(eval(Expr.Add(left=Expr.Literal(value=1), right=Expr.Literal(value=2))))
```

Every named function/method has typed parameters and an explicit `->` result.
You can give trailing parameters defaults, as in `func greet(name: String = "Ada") -> String:`.
A direct call may omit a suffix. The generated overloads evaluate missing
values from left to right on every call, with the module's names in scope.
Defaults cannot depend on parameters or the receiver or propagate an error.
A contract signature, Java override or lambda cannot declare them. A concrete
method that satisfies a Sprig contract may offer defaults on the concrete type.
`sprig api --json` marks these parameters with `hasDefault: true`.
A function value always takes every declared parameter.

A `func` inside a function or method is visible in its own body and to the
rest of that block. It can call itself, read earlier `let` bindings and
parameters (including their narrowed types), use fields and call enclosing
methods. Pass a mutable local as an argument or save a `let` first.
The local function inherits enclosing type parameters and constraints.
It has its own return, loop and error handling rules. Put `requires` on
the enclosing generic function. Local functions cannot declare their own
type parameters, exports or access modifiers.

In a lambda you can omit parameter types that the surrounding Sprig function
type or list element already determines. In `names.map(fn(n) => n.length())`,
`n` has the element type, including any `?`. Write `let size = fn(n: String) => n.length()`
when the binding gives no type, or `let size: fn(String) -> Int = fn(n) => n.length()`.
You can mix written and inferred parameters. The checker never works backwards
from the body. Annotate lambdas passed directly to Java to select an overload.

A function, module function or method name without a call is a function value
(`items.map(shout)`, `counter.bump`, `lists.sum`; a generic one writes its type
arguments, `identity[Int]`); `print` is one where a `fn(T) -> Unit` is expected
(`items.forEach(print)`). Function values are not compared with `==`.
Methods with no result use `-> Unit`. Imports come first. `let` binds once;
`var` permits rebinding. Local types may be inferred. Constructors for Sprig
classes and variant cases use named arguments; functions and JVM methods use
positional arguments. `match` lists every case and has no wildcard; cases that
share a body share a branch (`case Day.Sat, Day.Sun:`), which binds nothing.
An integer literal is decimal or hexadecimal (`0xFF`), a number may hold one
`_` between two digits (`1_000_000`), and a double-quoted string closes on its line.
A text block opens with `"""` and a line break. Both forms have the escapes `\"`, `\\`, `\n`, `\r`, `\t` and `\u{1F600}` (a code point).

```sprig
let html = """
    <p title="Sprig">
      Welcome
    </p>
    """
```

The opening line break is omitted. Each remaining LF, CR or CRLF becomes
one `\n`. The compiler removes the common leading spaces of nonblank lines,
including the closing delimiter's indentation, before decoding escapes.
Use `\t` for a tab and `\"` if a quote would end the block. A delimiter
on its own line keeps the preceding newline. Write `</p>"""` to omit it.
Imports still take a single-line path.

Use `Bytes` for binary data. `value.byte_at(i)` returns an unsigned `Int`
from 0 to 255. `value.slice(start, end)` includes the start and excludes
the end. Bounds are checked against `value.length()`. Content equality
and hashing make `Bytes` suitable for keys. See `sprig help bytes`.

Names follow what Sprig code already writes. A name you declare (function,
method, parameter, variable, field, module-level `let`, import alias) is
lower_snake_case (`read_utf8`, `max_by`, `user_id`); an acronym is lowercase
inside it (`write_utf8`, `escape_html`). Types are UpperCamelCase: classes,
contracts, variants, enums, their cases and type parameters (`HttpServer`,
`Expr.Literal`, `Color.Red`, `T`). There are no all-caps constants. The
built-in members of the native types (`toString`, `toFloatExact`, `divTrunc`,
`toIntOrNull`) and Java APIs (`ArrayList.add`, `Thread.MIN_PRIORITY`) keep
their camelCase names, and a method that implements or overrides a Java method
uses the Java name. Files and directories are `lower_snake_case.spr`; package
names are lowercase with hyphens (`sprig-web`). The all-caps enum cases of
sprig-cli (`FLAG`) and sprig-web (`GET`, `STRING`) predate this and stay.

Use `T?` for expected absence and narrow with `if value != null` before use.
The right side of a short-circuit `and`/`or` and the guarded block see the
narrowing: `if box != null and box.value > 0:` narrows `box` for `box.value`,
and `if text == null or text.length() == 0:` narrows `text` for `text.length()`.
Each `elif`, its condition included, and the `else` see every earlier condition
false: after `if count == null:`, an `elif verbose:` branch and the `else` use
`count` as `Int`. After an early exit (`if value == null:` followed by `return`,
`throw`, `break` or `continue`), the statements below see `value` as non-null,
in a function body and at the top level alike; with a chain, the conditions of
every branch that exits before the first one that can complete count. A name
declared `T?` may be compared with `null` again while it is narrowed; the check
is redundant and accepted. A `let`, a parameter and a loop variable always
narrow. A `var` declared in a function, a method or a block narrows until its
next assignment: a loop or a `try` block that assigns it keeps no check made
before it, for its later passes or its `catch` and `finally` blocks. A
module-level `var` and a field never narrow, since a call can assign them;
copy one into a `let` to check it.
`List[T]`/`Map[K,V]` are read-only; `MutableList`/`MutableMap` can change. A
mutable collection goes where the read-only type is expected, as the same
collection seen read-only (no copy; `toList()`/`toMap()` snapshot). The reverse
needs `toMutableList()`, and element types stay invariant.

When you use a list or map as a key, the map saves its contents as the key
expression is evaluated, before the value expression runs. This includes nested
collections and read-only views. Lookups use the contents you pass at lookup
time. Iteration and `keys()` give you separate copies of collection keys.
The same rule applies to set elements. Ordinary class instances keep their
identity, and storing a list as a map value still keeps the original list.
If the key type is nullable, you can write `table[null] = value`.

A Data class has public `let` fields of scalars, strings, enums, other data
classes, variants with data payloads or read-only collections of those values.
Nullable fields and recursive types are fine. A Data class cannot extend a Java
class or declare a member named `with`. Like variant cases, it snapshots
read-only collection fields at construction, including nested collections.
A generic declaration may use its own type parameters. Every instantiation
compares fields, but only one with data arguments can be copied with `.with`
or used as a structural key. A variant key likewise needs data payloads.
Keys must also pass the [float rule](numeric-semantics.md).
`lists.Pair`, `lists.Group`, `lists.Indexed`, `maps.Entry` and `json.Member`
opt in to Data.

`==`/`!=` compare numbers, `Bool`, `String`, enums, variants, lists and maps by
value. Classes compare by identity unless you write `conform Point to Data`.
Then `p == q` compares fields and `p.with(x=2)` makes a copy. A copy evaluates
the receiver once and replacements in written order. It reuses the other
fields without running their defaults. Two different
cases of one variant can be compared and are never equal, and a list or map
literal takes the other operand's type (`xs == []`). `in`, `contains`,
`indexOf` and `remove` find an element with the same `==`, so a Float NaN is
never found and `-0.0` finds `0.0`. `a.compareTo(b)` on
`Int`, `Int32`, `Float`, `Float32`, `Decimal`, `BigInt` and `String` takes the
receiver's own type and returns `Int32`, so `fn(a: Int, b: Int) => a.compareTo(b)`
is a Java `Comparator`. `==` and `!=` on nullable
`Int?`/`Int32?`/`Float?`/`Float32?`/`Bool?` values are null-safe and widen
to the common type (`Int32?` → `Int?`, `Float32?` → `Float?`); `<` and the
other orderings need a non-null value, so check for `null` first. A `T?` value is
not joined into a `String`; check it or give it a fallback with `or_else` first.
`for x in range(...)` counts without building a list; `range(...)` used as a
value is a `MutableList[Int]`. Binary operands evaluate left to right, each exactly
once, so `needle in haystack` evaluates `needle` first. Map indexing reads
return `V?`; `m[key] += x` requires an existing `key` and raises a catchable
`Error` when it is missing.
Errors are `Error("text")` or an error class: a class with a `message: String`
field plus `conform NotFound to Error(message)`. It is thrown, declared with
`throws NotFound`, caught by name or as `Error`, and shows its message like an
`Error`; a lambda that throws one has `throws Error`.
A handler can list disjoint alternatives (`catch problem: Missing, Expired:`).
Each checked exception must be reachable. The binding has type `Error` for
Sprig errors, the nearest common Java superclass for Java exceptions, or
`java.lang.Throwable` for a mixed group. Only the listed alternatives are
caught, even when the binding has a broader type.

`Int` is checked signed 64-bit, `Int32` checked signed 32-bit, `Float` is IEEE
binary64, and `Float32` binary32. No implicit lossy numeric conversion occurs.
See `sprig help numerics` for syntax and [numeric semantics](numeric-semantics.md) for details.
Generic declarations sit in a `generic T:` block. A generic call, constructor
or variant case with a payload infers its type arguments from its arguments
(`Box(value=1)` is a `Box[Int]`, `lists.sort_by(orders, fn(o: Order) => o.cents)`
needs no `[Order, Int]`); written arguments (`Box[Int](value=1)`) still work,
all or none. Nothing is inferred from the expected type, so `lists.first([])`,
`Option[Int].None` and type positions write their arguments. See
[generics](../language/generics.md).

The v0.7 design kit in `docs/history/design-kit/` includes unimplemented targets. Check
[feature status](feature-status.md) and [known limitations](known-limitations.md) before relying on
an advanced feature.

## Observe generated Java

```text
sprig build src/main.spr --emit-java-only -d generated --json
```

Loads imports and performs ordinary static checking, writes `generated/java/`,
then stops before javac. JSON includes `javaSources`, `mainClass`,
`generatedPackage`, `runtimePackage` and `javacInvoked=false`; invalid sources
still fail with normal diagnostics. A project's classes are generated into
`sprig.user.<project>`, a file outside a project into `sprig.user`. Add
`--with-runtime` to also write the runtime's sources, as
`sprig.user.<project>.runtime`, for a build tool that compiles the tree alone.
Normal `build` additionally compiles classes; `run --keep` retains temporary
Java for execution debugging and `run --stacktrace` restores the raw JVM stack
of an uncaught runtime failure. No extra transpile command is introduced.

`priv var count = 0` limits the name to the declaring file. You can put
`priv` before a top-level `let`, `var`, `func`, `class`, `enum`, `variant` or
`generic`, or before an individual field or method. Other files cannot use
or re-export the name. Private fields restrict construction to the file
and stay out of the printed text. Use a factory to expose construction.

Explicit facades: `import "./internal.spr" as internal`, then
`export internal.Widget`. Imports, exports, ordinary declarations/statements
appear in that order. See [module reexports](../language/module-reexports.md).

Expression `match` may initialize a binding or be returned directly. Every
case contains exactly one expression; results use explicit context or the
first non-null inferred type. Use statement match for multi-statement branches.
See [expression matches](../language/match-expressions.md).

Use `if ok: 1 else: 0` where you need a value, including inside a call or
a lambda. Parenthesize the choice as an operand. For `elif`, put each
branch's one expression on its own indented line outside grouping delimiters.
Both forms require `else`, type their results like expression `match` and
narrow like the `if` statement. An `if` that begins a statement always
takes an indented block. See [if expressions](../language/if-expressions.md).
