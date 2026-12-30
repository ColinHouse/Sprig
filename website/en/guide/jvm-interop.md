# JVM interop

Sprig compiles to Java before it runs, so the JDK's classes and Java libraries from Maven are right there for you to use. This page covers importing and calling Java classes, and the checks Sprig makes where your code meets Java.

The general rule is cautious. Unless Java says otherwise, Sprig assumes a returned value might be `null`: `toString()` is always a `String`, and a result the library annotates as non-null is a plain value (see below). In the other direction, what you pass to Java may not be `null` unless the parameter is annotated `@Nullable`.

The [JVM interop reference](/en/reference/jvm/interop) has the complete rules. To plug Sprig into an existing build such as Gradle or Loom, see [Gradle integration](/en/guide/gradle) and [Fabric mods](/en/guide/fabric). The [Java interop cookbook](/en/guide/java-interop-cookbook) works through five situations you'll meet again and again: nulls, exceptions, collections, callbacks and overloads.

## Importing and calling Java classes

<<< @/snippets/jvm_interop.spr

```text
9
4
Sprig!
2026
25
```

- `import java.lang.Math as Math` lets you refer to that class as `Math` in this file. Classes in `java.lang` need an import too; nothing is imported automatically.
- Constructors, static methods, instance methods and static fields are all available through that name.
- When a method is overloaded, Sprig picks the overload by argument types. If none matches you get `SPR-JVM-MEMBER`; if several fit equally well, `SPR-JVM-AMBIGUOUS`.

## Check what Java returns

Objects returned by Java methods, including boxed types such as `String` and `Integer`, are treated as possibly `null`. Check them before use:

<<< @/snippets/guide/jvm_nullable.spr

```text
true
```

Methods that return primitives (`long`, `int`, `double`, `boolean` and so on) never return `null`, so you can use those results directly.

In the other direction, an argument you pass to Java can't be `null` by default, even when the parameter type is `Object`. Check a `T?` value before you pass it to Java. Sprig reads nullability annotations: a result annotated `@NotNull`/`@NonNull` (or declared in a `@NullMarked` class or package) is a plain `T`, and a parameter annotated `@Nullable` accepts a `T?` or `null`. Run-time visible annotations (JSpecify, JSR-305) are read through reflection; annotations that live only in class files, like `org.jetbrains.annotations`, are read from the class file. Minecraft itself is JSpecify-annotated with `@NullMarked` on every package, so `Item.use` or `Component.literal` give you a plain value and only its `@Nullable` members are `T?`.

## Type mapping

| Java | Sprig (primitive) | Sprig (boxed or object) |
|---|---|---|
| `long` | `Int` | `Int?` |
| `int`, `short`, `byte` | `Int32` | `Int32?` |
| `double` | `Float` | `Float?` |
| `float` | `Float32` | `Float32?` |
| `boolean` | `Bool` | `Bool?` |
| `char` | `String` | `String?` |
| `void` | `Unit` | — |
| `String` and other object types | — | the nullable Sprig type `T?` |

A few things to watch for:

- **`Int` narrows to `int` with a check.** An `Int` passed where Java wants an `int` or `Integer` (a parameter, a constructor argument, a varargs element, a plain field assignment, or the result of a callback such as a comparator) is converted with a range check that fails at run time if the value doesn't fit. An exact `long` overload is still preferred, so `Math.max(a, b)` keeps using the `long` version. An integer literal that fits can also go to a `short` or `byte` parameter, but variables don't narrow to those, and `Float` never narrows to `float`, because that loses precision rather than range; use `toFloat32Exact()`.
- **A `char` parameter takes a one-character literal.** `char` and `Character` parameters accept only a string literal of exactly one UTF-16 unit. `"a"` works, but `"ab"` doesn't, and neither does `"😀"`, which one Java `char` can't hold. Sprig's own strings count positions in Unicode code points instead (see `sprig help strings`).

## Catching Java exceptions

A Java checked exception can go in a Sprig `throws` clause and be caught with `catch`:

<<< @/snippets/jvm_exceptions.spr

```text
example.com
bad uri
```

A caught Java exception shows Java's text, class name first, whether you print it, join it or call `toString()`. Its `message` is a `String?`, because Java's `getMessage()` may return `null`; check it before joining it. A Sprig `Error` shows only its message.

## Java collections and Sprig collections

A Java `List` or `Map` never turns into a Sprig collection by itself, and a Sprig collection is never quietly passed where Java expects one. When you need to convert, use the functions in `@std/jvm.spr`:

<<< @/snippets/guide/jvm_collections.spr

```text
2
3
2
```

- `list_snapshot` and `map_snapshot` copy a Java collection, in order, into a read-only Sprig `List` or `Map`. Whatever happens on the Java side afterwards doesn't affect the snapshot: above, `names` gets a third name, and `snapshot` still has two.
- `list_copy` and `map_copy` go the other way. They copy a Sprig collection into a separate Java `ArrayList` or `LinkedHashMap`, and from then on each side changes on its own.
- A `null` element, key or value in the Java collection causes a runtime error during the copy, so `null` never sneaks into a Sprig collection that doesn't allow it.
- The element type has to match the source; a mismatch is caught at check time.
- All of these functions declare `throws Error`, so handle that when you call them inside a function.

## Generic Java classes

Imported Java classes and generic methods can take concrete type arguments, like `ArrayList[String]()` above.

- Type arguments are kept intact. You can write `List[Map[String, Int32]]` or `Host.method[String](value)`, and type arguments inherited from a superclass or interface are recognized too.
- Results are still treated as possibly `null`, so `get` on an `ArrayList[String]` returns `String?`.
- A generic method's own type arguments are inferred when its arguments fix every one of them (`Collections.sort(names)`, `List.of(1, 2, 3)`); one that only the result mentions, or that only a lambda would fix, is written out (`Collectors.toList[Int]()`).
- A raw type (one with no type arguments) can't stand in for a parameterized one. `ArrayList[String]()` works as a `List[String]`; a raw `ArrayList()` doesn't.
- Wildcards keep their bounds: a `List<? extends Number>` result gives you `Number?` elements, a `List<? extends Number>` parameter takes an `ArrayList[Int]`, and anything that would write through `? extends` (like `add`) is rejected. Generic arrays (`T[]`) aren't supported; `sprig api` shows the reason code.

## Arrays and bytes

In Sprig, a Java array is a value you hold as a whole. You can receive it, check it for `null` and pass it unchanged to another Java method that expects a compatible array. You can't create, index, modify or loop over it in Sprig. There's no array syntax, and such code is rejected before javac runs, with `SPR-SYNTAX-ERROR` or `SPR-TYPE-OPERAND`. Overload resolution tells `byte[]`, `int[]`, `String[]` and `Object[]` apart, and whether one array type can be passed as another follows the JVM's own rules.

For a `byte[]`, take an immutable copy with `Bytes.fromJava`. Here you can inspect the UTF-8 bytes in hex after a round trip through a Java array.

<<< @/snippets/guide/jvm_bytes.spr

```text
5
5370726967
```

| Method | What it does |
|---|---|
| `bytes.from_utf8(text)` | Encode text as `Bytes` using UTF-8 |
| `bytes.to_utf8_or_null(data)` | Decode text, returning `null` for malformed UTF-8 |
| `data.length()` | Count the bytes as an `Int` |
| `data.byte_at(0)` | Read the first byte as an `Int` from 0 to 255. Check for empty input first |
| `bytes.to_hex(data)` | Write two lowercase hex digits per byte |

`toJava()` and `fromJava` both copy the bytes. Java code can modify its array without changing `data`.

## Callbacks and varargs

Where a Java method wants a *functional interface* (an interface with one abstract method: `Runnable`, `Comparator<T>`, `Consumer<? super T>`, `Predicate<? super T>` and the rest of `java.util.function`), you can pass a Sprig function value. The compiler derives the `fn(...) -> R` it expects from the interface method with the usual type mapping and emits the Java adapter for you:

<<< @/snippets/jvm_callables.spr

```text
ada
grace
true
config.json
false
a/b/c
```

- Parameter types have to match exactly; a `void` method accepts a lambda with any result. `Comparator.compare` returns `int`, so the lambda returns `Int32` (`a.compareTo(b)` does) or an `Int`, which is narrowed with a run-time range check like any other `Int` passed to an `int`.
- Wildcards inside the interface's type arguments are fine: a lambda implementing `Consumer<String>` is a `Consumer<? super String>`.
- A method's own type variables are inferred only from plain arguments, never from a lambda: `names.forEach` works because `ArrayList[String]` fixes `E`, while `stream.map(fn(...) => ...)` needs `stream.map[String](...)` because only the lambda would say what `R` is.
- A function value whose type says `throws Error` can't cross into Java, because Java can't see the clause (`SPR-TYPE-CALLABLE-THROWS`). Handle the error inside a named function and pass a lambda that calls it.

A varargs parameter (`String...`) takes the trailing arguments, zero or more, which the compiler packs into the array; an opaque Java array of exactly that class is passed through as it is. Fixed-arity overloads are tried first. `Path.of("etc", "sprig")`, `Files.exists(path)`, `String.format(...)` and `String.join(...)` all work this way. Only a type-variable element (`T...`, as in `Arrays.asList`) is still rejected.

## Look it up before you write it

Before writing code against a Java class, ask `sprig api` how Sprig sees it. It lists each member's Sprig signature, whether you can use it and, if not, why. With `--json`, that information is in fields such as `interopLevel`, `interopReasonCodes` and `adaptation`:

```bash
sprig api java.time.LocalDate --member parse
sprig api com.example.Client --classpath lib/client.jar --json
```

Want to extend a Java class and override a protected method, like `next` of `java.util.Random`? It isn't in the public lists; `sprig api java.util.Random --member next` shows it under `protectedMethods`. Override it with the same signature in a class declared with `conform C to Random(seed) as parent`, and call the inherited version as `parent.next(bits)`.

If you use a Java class a lot, `sprig wrap` can generate a Sprig wrapper file for it. The result is ordinary source code that you're free to edit:

```bash
sprig wrap com.example.Client --out src/client.spr --classpath lib/client.jar
```

Before writing the file, `wrap` checks the generated code against the same classpath. It won't overwrite an existing file unless you pass `--force`. The [wrapper generator reference](/en/reference/jvm/wrap) has the full rules.

## Deprecated Java APIs

When a Java library marks something `@Deprecated`, Sprig tells you where your code uses it. This program still runs:

<<< @/snippets/guide/jvm_deprecated.spr

```text
2026
```

`sprig check` and `sprig run` also print a warning for each use, on standard error:

```text
SPR-JVM-DEPRECATED [TYPE] main.spr:3:12: warning: Calling deprecated Java constructor java.util.Date(int, int, int)
  hint: The Java library's documentation names the replacement; 'sprig api CLASS --member NAME' shows which overloads are deprecated.
SPR-JVM-DEPRECATED [TYPE] main.spr:4:12: warning: Calling deprecated Java method java.util.Date.getYear()
2 warning(s); run 'sprig explain <code>' for details on a diagnostic code.
```

- A warning has the code `SPR-JVM-DEPRECATED` and the word `warning:` after the location. It doesn't fail the command: the exit status is still 0, and `--json` reports it with `"severity": "warning"`.
- You get one for calling a deprecated constructor or method, reading or writing a deprecated field, overriding a deprecated method in a class that `conform`s to a Java class or interface, and importing a deprecated class.
- The message names the exact overload, because `URLDecoder.decode(String)` is deprecated while `decode(String, String)` is not. `(marked for removal)` means the library plans to delete it.
- `sprig api java.util.Date --member getYear` shows `(deprecated: true, forRemoval: false)` next to each deprecated member; in `--json` these are the `deprecated` and `forRemoval` fields.

Sprig doesn't pick a replacement for you. The library's documentation says what to call instead.

## Not supported yet

- **Array syntax**: there are no array literals, array type annotations, indexing or loops over arrays; arrays can only be passed along.
- **Wildcard syntax**: a wildcard-typed value can be held and passed on, but you can't write a wildcard in a Sprig declaration, and nothing can be added through `? extends`. Deeply nested builder APIs such as Brigadier may still want a small Java adapter; see [Fabric mods](/en/guide/fabric).
- **Varargs of a type variable** (`T...`): there is no element class to pack into.
- **Java generic inference from the result or a lambda**: a method's type parameters are inferred when its arguments fix every one of them exactly (`Collections.sort(names)`, `List.of(1, 2, 3)`, `Objects.requireNonNullElse(a, b)`); one that only the result mentions, or that only a lambda would fix, is written (`Collectors.toList[Int]()`, `stream.map[String](...)`). Java generic types always take written arguments, and there's no variance. A single recursive bound such as `T extends Comparable<? super T>` is checked on the arguments; intersection bounds (`Collections.max`) are still rejected.
- **Nullability defaults without annotations**: a library that annotates nothing keeps Sprig's conservative rule, every reference result is `T?`; only annotations (run-time visible or read from the class file) and `@NullMarked`-style defaults change that.
- **Arithmetic inside Java**: an `int` overflow inside a Java method doesn't raise Sprig's numeric error.

The full list is in [known limitations](/en/reference/language/known-limitations).
