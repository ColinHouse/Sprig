# Implemented JVM interop (main, after v0.11.0-beta.1)

For verified before/after recipes, read the [Java interop cookbook](https://colinhouse.github.io/Sprig/en/guide/java-interop-cookbook) ([中文](https://colinhouse.github.io/Sprig/guide/java-interop-cookbook)).

Import a public class with an alias, then call public constructors, static
methods, instance methods, or fields. The class must live in a named package:
generated Sprig classes are emitted into `sprig.user` (a project's into
`sprig.user.<project>`), and Java cannot reference
a type from the unnamed package there, so importing such a class is rejected
with `SPR-JVM-CLASS` instead of failing later inside `javac`. Java calls use
positional arguments.
The compiler resolves overloads before Java generation; generated code calls
Java directly. It never initializes a class while `sprig api` or `sprig check`
indexes its metadata.

```sprig
import java.time.LocalDate as LocalDate

let date = LocalDate.of(2026, 9, 25)
if date != null:
    print(date.getYear())
```

For Java framework callbacks, `conform C to J` declares a foreign JVM
conformance between an existing Sprig class and an imported Java interface; see
[foreign JVM conformance](../jvm/conformance.md). That declaration adds no methods
and performs no adaptation.

`sprig api java.time.LocalDate --json` reports Java and mapped Sprig parameter
and return types, static/instance status, overloads, checked exceptions,
generic signatures, and `usableFromSprig`/`unusableReason`. Use
`--member of` to return only that member's overloads. `interopLevel` is the
shared classification the checker uses: `direct` (no generic or array shape),
`concrete-generic` (every argument is concrete and preserved), `opaque-array`
(array values cross unchanged), `adaptable` (an explicit collection adapter is
available), `sprig-callable` (concrete Fn0..Fn8 slots), `java-callable` (a
functional-interface parameter accepts a Sprig `fn` value through a generated
adapter), `erased-generic`
(generic information exists but this raw context binds the erased boundary) and
`unsupported`. Additive machine-readable fields are
`interopReasonCodes` (stable ids such as `varargs-expansion`,
`java-callable-adapter`, `wildcard-bounds`, `raw-generic-boundary`,
`explicit-type-arguments-required`, `generic-bound-type-variable`, `generic-bound-recursive`, `generic-array-unsupported`,
`generic-bound-unsupported`, `generic-wrapper-unsupported`,
`array-source-syntax-unavailable`, `bridge-superseded`), `parameterTypeShapes`/`returnTypeShape` (recursive
`class`/`parameterized`/`type-variable`/`wildcard`/`generic-array`/`array`
shapes), `adaptation` (the explicit helper when one exists),
`sprigBoundaryType`, and method `typeParameters`. The legacy `usableFromSprig`
field means only that binding/emission is possible, not that a generic contract
is safe. Reflected public fields are ordered by field name and then full Java
signature; inherited fields hidden by a same-named declaration remain visible
as distinct rows in that deterministic order.
Instance methods carry `access` (`public` or `protected`) and `final`.
`protectedMethods` lists the protected instance methods of a non-final class
and its superclasses, such as `java.util.Random.next(int)`. A Sprig program
cannot call them on a value, but a class declared with
`conform C to J(...) as NAME` overrides them by signature and calls the
inherited version as `NAME.m(...)` (see [the parent view](conformance.md)).
The list is empty for interfaces and final classes, and `--member` filters it
like the other categories.
Java reference and
boxed return values are conservatively nullable, except `toString()`, whose
`String` result is non-null by `Object`'s contract. Java reference parameters,
including `Object`, require a non-null Sprig argument because the compiler
does not infer a null contract from the Java type. Concrete generic arguments
are preserved: `List<String>` maps to `java.util.List[String]?`, which is
distinguishable from a Sprig native `List[String]` in metadata and diagnostics.

Primitive mappings: `long -> Int`, `int/short/byte -> Int32`, `double ->
Float`, `float -> Float32`, `boolean -> Bool`, `char -> String`. Boxed return
values map to nullable counterparts unless an annotation says otherwise (see
[Nullability annotations](#nullability-annotations)). Java `Character`, `Short`, and `Byte`
results are adapted to nullable Sprig `String` and `Int32` values without
losing null. A `char` or `Character` parameter accepts only a single UTF-16
unit Sprig string literal; an arbitrary `String` is rejected because it may
be empty or longer. Direct writes to Java fields needing these adapters are
unsupported; use an explicit Java setter. An `Int` passed to an
`int`/`Integer` parameter, constructor argument, varargs element, plain field
write or callback result is narrowed with a run-time range check, and an exact
`long` overload is still preferred; an integer literal matches an `int`, `short`
or `byte` formal only when it fits, so `toBinaryString(4294967296)` is rejected
at check time (`SPR-JVM-MEMBER`, the candidate's reason names the literal); every other narrowing or potentially lossy
numeric conversion (`Float` to `float`, `Int` to `short`) requires an explicit
Sprig operation. See `docs/language/numeric-semantics.md`.

## Java deprecation

`sprig api` reports `deprecated` and `forRemoval` for the class and for each
constructor, method (protected methods included) and field. They reflect
`java.lang.Deprecated` on that declaration itself: a deprecated superclass does
not make a subclass deprecated, an inherited member keeps the metadata of the
member that declares it, and an override without the annotation is not
deprecated. Text output shows `(deprecated: true, forRemoval: false)` after a
deprecated declaration.

A program that uses a deprecated declaration gets the warning
`SPR-JVM-DEPRECATED` at the Sprig source location of each use:

| Use | Message |
|---|---|
| a call | `Calling deprecated Java method java.net.URLDecoder.decode(String)` |
| a constructor call, or the superclass constructor that `conform` selects | `Calling deprecated Java constructor java.util.Date(int, int, int)` |
| a field read or write | `Accessing deprecated Java field java.math.BigDecimal.ROUND_HALF_UP` |
| a method of a conforming class that overrides or implements it | `Overriding deprecated Java method ...` |
| an import of the class | `Importing deprecated Java class java.util.Observable` |

`(marked for removal)` follows when the annotation sets `forRemoval`. The
message names the selected overload with its parameter types, since one
overload may be deprecated while another is not, and only the selected one is
checked. Calls through the parent view of a class that extends a Java class
are calls like any other.

A warning never changes overload selection, whether a signature is supported,
or the exit status: a program with only warnings checks, builds and runs with
status 0. In text output the location is followed by `warning:`, and the
closing line counts warnings apart from errors (`1 error(s), 2 warning(s)`). In
JSON the diagnostic has `"severity": "warning"`, and `data` holds `member`
(`java.util.Date.getYear`, or `...<init>` for a constructor), `javaSignature`
(the string `sprig api` shows for that member), `deprecated` and `forRemoval`;
for an import, `data` holds `class` instead of the first two. The language
server publishes it as a warning. Sprig does not suggest a replacement; the
library's documentation does.

## Nullability annotations

Java reference results are nullable and reference parameters non-null by
default. Nullability annotations change that, whether they are kept at run
time or only in the class file, matched by simple name so every library's
spelling counts:

- a result or a public field annotated `NotNull`, `NonNull` or `Nonnull` (as a
  declaration or a type-use annotation) is a plain `T`; `Nullable` or
  `CheckForNull` keeps `T?`;
- a parameter annotated `Nullable` or `CheckForNull` accepts a `T?` or `null`
  when the value crosses without conversion (an `Int?` is already a `Long`; an
  `Int?` for an `Integer` slot would need narrowing and stays rejected);
- `NullMarked` or `NonNullApi` on a method, a class, an enclosing class, the
  package or the module, and `MethodsReturnNonnullByDefault`/
  `FieldsAreNonnullByDefault` on a package, make unannotated results and
  fields non-null; `NullUnmarked` cancels the default. The innermost marker
  wins, as JSpecify specifies: a `@NullUnmarked` method inside a
  `@NullMarked` class has a nullable result again. Parameters are never made
  nullable by a default.

`sprig api` reports the outcome: `nullableResult` is false and
`sprigReturnType`/`sprigType` drop the `?` for a non-null result or field, and
`sprigParameterTypes` shows `T?` for a nullable parameter. Annotations with
RUNTIME retention (JSpecify, JSR-305 `javax.annotation`/`jakarta.annotation`,
the Checker Framework, Spring) are read through reflection; those kept only in
class files (CLASS retention: `org.jetbrains.annotations`, the Android and
Eclipse ones) are read from the declaring class's file, so they count too, even
when the annotation class is absent from the classpath. Minecraft (Mojang
mappings) is JSpecify-annotated with `@NullMarked` on every package, so its
unannotated results and fields are non-null and its `@Nullable` members keep
`T?`; Fabric Loader uses `org.jetbrains.annotations`.

## Arrays

Java arrays are opaque foreign values. A public array parameter or result is
`opaque-array`: receive it, null-check it, pass it unchanged to another Java
member expecting a compatible array class, or return it through another call.
Overload resolution distinguishes `byte[]`, `int[]`, `String[]` and `Object[]`,
and array covariance follows the actual JVM class. Sprig has no array literal,
annotation, indexing, assignment or iteration syntax; those attempts are
rejected before `javac` (`SPR-SYNTAX-ERROR` or `SPR-TYPE-OPERAND`). A varargs
parameter is applicable in two forms (`varargs-expansion`): the trailing
arguments, zero or more, each checked against the element type and packed by
the compiler into a new array; or exactly one opaque array of the element
class, passed through. Fixed-arity candidates are tried first and the expanded
form only when none applies, as in Java; ties are `SPR-JVM-AMBIGUOUS`. A
type-variable element (`T...`) stays `generic-array-unsupported`.

A parameter whose type is a public functional interface (one abstract method,
`Object`'s methods excluded, no method type parameters, at most eight
parameters) accepts a Sprig function value (`java-callable-adapter`). The
expected `fn(...) -> R` is derived from the interface method with the ordinary
mapping: parameters must match exactly, `void` accepts any result, an
`int`/`Integer` result also takes a lambda returning `Int` (narrowed with a
run-time range check, as a parameter is), a wildcard
inside the interface's type arguments reads as its bound (a lambda implementing
`Consumer<String>` satisfies `Consumer<? super String>`), and type variables are
bound through the receiver, explicit `method[Type]` arguments or the other
plain arguments, never through the lambda itself. A value
whose type declares `throws Error` is rejected with `SPR-TYPE-CALLABLE-THROWS`,
because Java cannot see the clause. The generated code is a Java lambda with
explicitly typed parameters that calls the Sprig `Fn` object; a `null` passed
in from Java for a non-nullable parameter fails at the boundary like any other
`Fn` argument.

Use `Bytes.fromJava(array)` after a null check on a Java `byte[]` result.
The conversion copies the array. `value.toJava()` gives you a fresh, non-null
`byte[]` that you can pass to a Java method. Sprig uses `Bytes` for content
equality and retains opaque JVM identity for the array itself.

`byte[]` is the common binary boundary. `sprig.runtime.jvm.HostBytes` provides
explicit helpers: `utf8(String) -> byte[]`, `utf8String(byte[]) -> String`
(strict UTF-8; malformed bytes raise a runtime error instead of replacing),
`length(byte[]) -> Int` and lowercase `hex(byte[]) -> String`. Conversion is
never implicit and `byte[]` remains a JVM value.

## Concrete Java generics

Explicit type arguments can be applied to imported Java classes and methods:

```sprig
import java.util.ArrayList as ArrayList
let values = ArrayList[String]()
values.add("x")
let first = values.get(0)          # String?
```

`Box[String]`, `List[Map[String, Int32]]` and explicit generic methods such as
`Host.method[String](value)` preserve their concrete arguments. Use non-nullable
type arguments for Java classes and methods, as in `Collections.emptyList[String]()`.
When you write type arguments, only overloads with that many method type
parameters can match. For example, write `Math.max(3, 5)` without brackets. Class type
variables resolve through the receiver. For a Java method with `<V, T extends V>`,
Sprig checks `T` against the actual `V` (`generic-bound-type-variable`).
A class with `conform Work to Runnable` satisfies `T extends Runnable`.
Boxed numeric types keep their identity here. For example, `Int32` does not
extend `Int`. The receiver also supplies bindings for inherited interfaces and
superclasses (`Source[String]` reached through `StringSource`). Java reference
results stay conservatively nullable: `ArrayList[String].get` is `String?`, not
`String`. A method's own type parameters are inferred from its arguments when
they fix every parameter exactly: a formal `T` takes the argument's type, a
formal `List<T>` the element type of an `ArrayList[String]` argument, and a
parameter that appears twice must get the same type (`pick("a", 1)` is
rejected). A lambda, a Java callable, `null`, a nullable value, a Sprig
collection or a raw Java value says nothing, and the expected type is never
used, so `Collectors.toList()` and `Collections.emptyList()` still take written
arguments (`Collectors.toList[Int]()`); a call that neither infers nor writes
them is rejected with the candidate's reason `type arguments not inferable`
(the member's code stays `explicit-type-arguments-required`). A single
recursive bound such as `T extends Comparable<? super T>` is accepted and
checked at each call against the written or inferred arguments
(`generic-bound-recursive`: `Collections.sort(names)` works for
`ArrayList[String]`); intersection bounds (`Collections.max`) and generic
arrays `T[]` are rejected (`generic-bound-unsupported`,
`generic-array-unsupported`), and imported class type-parameter bounds are
validated at check time (simple class/interface bounds only). An `Fn0..Fn8`
parameter or result whose type arguments are the method's or class's type
variables is usable once those are bound: `HostScope.spawn[T](work)` takes a
`fn() -> T`, which is how `@std/concurrent.spr` hands Sprig function values to
its Java kernel.

Raw evidence never becomes concrete evidence. A raw generic value cannot be
assigned to, or passed where, a concrete parameterized type is expected;
concrete arguments are checked invariantly and subtype conversions project
arguments through the hierarchy (`ArrayList[String]` is accepted as
`List[String]`; a raw `ArrayList()` is not). Concrete-to-raw stays an erased
boundary: a raw receiver such as `ArrayList()` keeps its previous erased
behavior and `api` labels it `erased-generic`. The same rule covers the Sprig
collection images: a raw `SprigList`/`SprigMap` result never becomes
`List[T]`/`Map[K,V]`; only a concrete `SprigList[T]` matches, and mismatched
arguments are rejected. Concrete generic targets such as
`Comparable[String]` also use the projection, so `String` is accepted while
`Int32` or an unrelated reference is not.

Wildcards keep their bounds. A result such as `List<? extends Number>` is
typed `java.util.List[? extends Number]?`: an element read through it (`get`,
`forEach`) has the upper bound (`Number?`), and a member that would write
through it (`add(E)`, `addAll(Collection<? extends E>)`, a field of type `T` on a
`Holder<? extends Number>`) is rejected with `SPR-JVM-MEMBER`, because no type
can be passed in, exactly as Java's capture rule says. A `? super Long` slot
reads as `Object?` and accepts an `Int`. A parameter such as
`List<? extends Number>` accepts any Java `List` whose element fits the bound
(`ArrayList[Int]`, `ArrayList[Float]`, not `ArrayList[String]`), a `? super X`
parameter accepts an element type that `X` fits, and a bare `?`
(`Collection<?>`, `Class<?>`) accepts anything, including a raw value. A
wildcard value fits another wildcard only when the bounds contain it
(`? extends Integer` fits `? extends Number`) and never fits a concrete
argument, so a `List<? extends Number>` is not a `List[Number]`. Such members
carry the `wildcard-bounds` reason code in `sprig api`. Sprig itself has no
wildcard syntax: a wildcard-typed value can be held and passed on, but not
written in a declaration. Public fields keep their generic signature on every
owner (`List<String>` reads as `java.util.List[String]?`), as `sprig api`
reports.

Shape inspection is recursive for members and fields: a generic array nested
inside a parameterized type (`List<T[]>`) is rejected with
`generic-array-unsupported` in both `sprig api` and the checker. `Short`,
`Byte` and `Character` need value adapters, so they are rejected in generic
argument position with `generic-wrapper-unsupported`; direct Java calls keep
their scalar adapters.

## Collection adapters

Java collections never convert implicitly to Sprig collections and a Sprig
list/map is never silently accepted for a Java collection formal. The explicit
adapters live in `@std/jvm.spr`:

```sprig
import "@std/jvm.spr" as jvm

let foreign = SomeJavaApi.names()
if foreign != null:
    let names = jvm.list_snapshot[String](foreign)   # immutable Sprig List[String]
    let copy = jvm.list_copy[String](names)          # independent java.util.ArrayList
    SomeJavaApi.acceptNames(copy)
```

The façade ties the element type to the source (`list_snapshot(source:
JavaList[T])`, `map_snapshot(source: JavaMap[K, V])`), so
`jvm.list_snapshot[String]` of a `List[Int32]` is rejected by the checker, not
at runtime. `list_snapshot`/`map_snapshot` copy in list order (map iteration
order) and validate non-null contents: a Java null element/key/value raises a
runtime error instead of leaking into a non-null Sprig collection. `list_copy`/
`map_copy` build independent `ArrayList`/`LinkedHashMap` copies; later mutation
on either side is not visible on the other. The adapters are the only bridge:
no implicit assignment conversion is added.

When you return a `SprigMap` or `SprigMutableMap` from Java, its constructor
copies entries in iteration order. Later writes to the source Java map stay
local to that map. Sprig lists and maps used as keys are copied recursively,
including nested collections. Iterating keys gives you detached copies.
Values keep their original references. See the
[collection rules](../language/quick-reference.md).

## Wrapping a library

`sprig wrap` turns an imported Java class into ordinary, editable Sprig source
using the same classpath and the same shared support classification as
`sprig api`; unsupported members are skipped with structured reason codes
instead of guessed. See [the wrapper generator](../jvm/wrap.md) for the command,
mapping policy and overwrite rules. For framework builds (dependency and
classpath owned by a host build system such as Gradle/Loom), the website guide
[Fabric / JVM framework integration](https://colinhouse.github.io/Sprig/en/guide/fabric) records a
verified end-to-end wiring, while the mechanics remain framework-independent.

Pass a local classpath to all related commands:

```text
sprig api com.example.Widget --classpath lib/widget.jar --json
sprig check app.spr --classpath lib/widget.jar --json
sprig build app.spr --classpath lib/widget.jar -d build/app
sprig run app.spr --classpath lib/widget.jar
```

Manifest `[[jvm]]` dependencies are resolved by `sprig resolve` using Apache
Resolver; `api/check/build/run/doctor` automatically use the locked project JARs.
Repeat `--classpath` or use the platform path separator for additional local
entries, or pass `--classpath-file FILE` with one entry per line (blank lines
and `#` comments ignored), the form build tools use because a long classpath
does not fit the Windows command line. Relative paths resolve against cwd. JDK/runtime classes, then locked
JARs in recorded order, then explicit entries: first application entry wins.
Compiler implementation JARs do not leak into application imports. Missing
explicit entries raise `SPR-JVM-CLASSPATH`; missing/corrupt locked artifacts
raise `SPR-DEP-OFFLINE`/`SPR-DEP-CHECKSUM`. Class initialization occurs only when
the user program executes that class. See [dependencies](../projects/dependencies.md).

`sprig api` includes Java's declared exception types. Inside a named Sprig
function, checked Java exceptions must be caught or covered by that function's
`throws` declaration. Top-level module statements currently may leave a
checked Java exception uncaught; it then aborts the program at runtime, or,
when a call from Java started the statements, fails that call as the cause of an
`IllegalStateException` (see [Gradle integration](gradle.md#calling-sprig-code-from-java)). This
top-level rule is provisional, as described in [known limitations](../language/known-limitations.md). Java
library arithmetic and nullability are not magically upgraded to Sprig's
checked numeric or non-null contracts. A caught Java exception's `message` is
`getMessage()`, a `String?`; Sprig's `Error` (and the first-party errors built on
it) always has a `String` message. In Sprig, `toString()` on any exception value
gives the text `print` shows: the message for an `Error`, Java's
`ClassName: message` for a Java exception. Java code that turns an `Error` into
text, such as `String.valueOf` or a Java collection's `toString()`, still sees
`sprig.runtime.SprigError: message`.

## Sprig-owned callable ABI

A source `fn(A) -> R` can be passed to a Java formal `sprig.runtime.Fn1<A,R>`
(and Fn0 and Fn2 through Fn8) only when its concrete boxed parameter/result types agree
invariantly. `Long` maps to Int, Integer to Int32, Double to Float, Float to
Float32, Boolean to Bool, String to String; other concrete Java references retain
their Java type. `Void` is permitted only as a Unit result. Character/Short/Byte,
arrays, raw Fn types, wildcard/type-variable slots and general parameterized
Java slots are rejected. There is no arbitrary SAM conversion.

Java callback results remain nullable **function values** and must be narrowed
before invocation. Fn generic slots contractually hold non-null values, except
Void as Unit. Generated lambdas reject null incoming arguments and invocation
rejects a null result when the source result type is non-null. Java libraries
can still throw unchecked exceptions; these are runtime failures, not proof of
successful interop. Callable types cannot carry checked effects in this version.
`sprig api` reports source callable signatures and `sprigCallableBoundary`.

Text `sprig run` streams program stdout and inherits stdin. JSON run captures
output until termination to retain one structured result. The CLI stops its
child JVM when it exits, which supports persistent servers in editor terminals.
