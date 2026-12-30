# 泛型

你可以在 `generic` 块里用一个字母代表多种类型。调用时，Sprig 先看你传了什么，再看这次调用要返回什么。

先看一个完整的例子：

<<< @/snippets/generics.spr

```text
42
```

## 声明泛型

把类、variant 或函数放进 `generic` 块里：

```sprig
generic T:
    class Box:
        let value: T
```

- 一个块可以声明多个类型参数，比如 `generic K, V:`。参数名不能重复。
- 类型参数只在块里有效，在块外用 `T` 会报 `SPR-NAME-UNRESOLVED`。

## 类型参数

参数已经给出所需的类型时，可以省略方括号。

```sprig
let box = Box(value=42)                    # Box[Int]
let value = identity("pear")               # identity[String]
let entry = Entry(key="age", value=18)     # Entry[String, Int]
let some = Option.Some(value=1)            # Option[Int].Some
let groups = lists.group_by(orders, fn(o: Order) => o.customer)   # group_by[Order, String]
```

也可以显式给出全部类型参数，按声明顺序写。在类型标注里，方括号不能省略。

```sprig
let box = Box[Int](value=42)
let none = Option[Int].None                # 没有载荷的情况没有实参可看
let entries: List[Entry[String, Int]] = [] # 写在类型里的，总是要写
```

编译器是这样算的：

- 先看这次调用传了什么。缺少的信息可以从这里的变量类型、返回类型或参数类型补齐，后面的语句不会影响这次推断。
- 不带类型的数字只在别的实参都没说明类型时才算数。如果 `small` 是 `Int32`，`lists.sorted([small, 8])` 排的是 `Int32`，`8` 也跟着变成 `Int32`；单独写 `lists.sorted([1, 2])`，排的就是 `Int`。
- `null`、`[]` 和 `{}` 什么也说明不了。有元素的列表或 map 字面量按元素算。如果直接传给普通的 `T`，字面量就作为一个整体来算，而且只在别的实参都没说明 `T` 时才算数：单独写 `identity([1])` 得到 `MutableList[Int]`，和 `let xs = [1]` 一样；旁边有一个 `List[Int]` 的值时，这个字面量也会变成 `List[Int]`。
- lambda 参数写了什么类型，就按什么类型算，函数体给出结果类型。在 `main` 上，如果列表已经确定了 `o` 的类型，你可以写 `lists.sort_by(orders, fn(o) => o.cents)`。用 v0.11.0-beta.1 时，仍需写 `fn(o: Order)`。
- 几个实参给出的类型不一样时，取其他类型都能放进去的那一个：`Int32` 和 `Int` 得到 `Int`，同一个 variant 的两种情况得到这个 variant。找不到这样的类型，调用就报错。
- `ArrayList[String]` 这样的 Java 泛型类型，类型参数总是要写。Java 泛型方法自己的类型参数，实参能唯一确定时会推断（`Collections.sort(names)`）；只出现在返回值里的，或者只能靠 lambda 确定的，要自己写，见 [JVM 互操作](/guide/jvm-interop)。

推断完，编译器还会按推断出的类型检查每个实参。下面的调用没有元素，也没写结果类型，编译器缺了一条信息。

<<< @/snippets/guide/generics_missing_args.spr

```text
SPR-TYPE-GENERIC-ARGS-REQUIRED [TYPE] main.spr:3:13: Cannot infer type argument T of 'lists.first': argument 1 is an empty list, which says nothing about T
  hint: Write lists.first[Type](...) with T spelled out, or give the result a type.
1 error(s); run 'sprig explain <code>' for details on a diagnostic code.
```

写成 `let first: String? = lists.first([])` 或 `let first = lists.first[String]([])` 都可以。两个实参对不上的时候，这条错误会把两边都说出来，比如 `T is String from argument 1 but Bool from argument 2`。如果是实参的形状本身不对，比如该传函数的地方传了数字，报的就是普通的类型不匹配，因为这时写出类型参数也没用。

类型参数的个数写错了，会报 `SPR-TYPE-GENERIC-ARITY`。在类型的位置只写 `Box`、不带参数，或者给不是泛型的类型加了参数，都属于这种情况。

## 类型参数能做什么

在泛型声明里面，`T` 类型的值可以赋值、传参、返回，也可以放进兼容的泛型容器。但默认它没有运算符，也没有方法。`value + value` 会报 `SPR-TYPE-OPERAND`。

能额外开放的能力有两种，都写在函数体的最前面。第一种是相等比较：写上 `requires T: Equatable`，就可以对 `T` 用 `==` 和 `!=`，按值比较：

<<< @/snippets/guide/generics_equatable.spr

```text
true
false
```

第二种是比较大小：写上 `requires T: Comparable`，就可以对 `T` 用 `<`、`<=`、`>`、`>=`，也可以对 `MutableList[T]` 调用 `sort()`：

<<< @/snippets/guide/generics_comparable.spr

```text
9
pear
[0.5, 1.0, 2.5]
```

- 能比较大小的类型是 `Int`、`Int32`、`Float`、`Float32`、`Decimal`、`BigInt` 和 `String`，也就是本来就能用 `<` 的那些类型。另外，如果调用方自己的类型参数也写了 `requires X: Comparable`，也可以传进去。
- 比较的结果和直接比较具体类型完全一样，比如浮点数和 NaN 比较一律是 false。
- 每次调用都会检查，不管类型参数是你写的还是编译器算出来的。传了不能比较大小的类型，会在调用的地方报错：

<<< @/snippets/guide/generics_comparable_bool.spr

```text
SPR-GENERIC-CONSTRAINT [TYPE] main.spr:8:7: Type argument 'Bool' for T is not Comparable, which 'larger' requires (expected Comparable type, actual Bool)
  hint: Comparable types are Int, Int32, Float, Float32, Decimal, BigInt and String; for other types, pass an explicit comparison function.
```

两种能力互不包含：写了 `Comparable` 不代表能用 `==`，两样都要用就写两行 `requires`。除了这两种，写别的能力名会报 `SPR-GENERIC-CONSTRAINT`。

## 可空的类型参数

如果声明里直接存的是 `T`，那么 `Box[String?]` 没有问题。但如果声明自己已经写了 `T?`：

```sprig
generic T:
    class Box:
        let value: T?
```

再写 `Box[String?]` 就会报 `SPR-TYPE-GENERIC-NULLABLE`：这个位置可不可以为空，已经由声明决定了。写 `Box[String]` 就好。

编译器自己算类型参数时也守同样的规矩。`String?` 传给声明里写成 `T?` 的参数，`T` 就是 `String`，所以 `Box(value=maybe)` 是 `Box[String]`。传给普通的 `T`，`T` 就是 `String?`；但如果声明在别处写了 `T?`，`T` 就是 `String`，这个可能为空的实参会被报出来，和写明 `[String]` 时一样。

## 在你调用的地方再查一遍

泛型函数和类只检查一遍，那时 `T` 代表任意类型。要看具体类型的规矩，会在每次调用或构造时用传进来的类型再查一遍，不管类型参数是写出来的还是编译器算出来的，函数体里怎么用 `T` 也算在内。用 `T` 当键的 map 字面量，或者把 `List[T]` 交给 `sets.of`，都会让 `T` 成为 `Map` 的键，所以传 `Float` 会在你调用的地方报错：

<<< @/snippets/guide/generics_float_key.spr

```text
SPR-NUM-CONVERSION [TYPE] main.spr:6:7: Float and Float32 cannot be Map keys: NaN and signed zero have no stable key equality
  hint: Rejected inside 'seen_before' with T = Float, at main.spr:3:20. Use an explicit quantized Int key or Decimal key.
```

键里藏着浮点数也一样。比如 `sets.of([[0.5]])` 会报错，因为每个列表里都有 `Float`。你可以换用整数毫秒数这样的键。包含 NaN 的列表和它自己比较仍然相等，和另一个内容相同的列表比较却可能不相等。

hint 会说明这个类型最后落在泛型代码的哪个位置，哪怕那段代码在 `@std/sets.spr` 这样的库里。上面的可空规则也是这样：一个 `String?` 一路传到写了 `T?` 的声明，也在你调用的地方报错。

## 泛型 variant

构造泛型 variant 时也能从结果补齐类型。你可以写 `let n: Option[Int] = Option.None` 或 `let n = Option[Int].None`。`match` 的分支里只写情况的名字。

<<< @/snippets/guide/generics_option.spr

```text
some 1
none
```

`match` 照样要穷尽。以后给 `Option` 加了新的情况，所有漏掉它的 `match` 都会报 `SPR-MATCH-NONEXHAUSTIVE`。

## 方括号什么时候是下标

`values[index]` 仍然是下标访问，不会被当成类型参数。编译器看方括号前面的名字来判断：如果是一个泛型声明，方括号里就是类型参数，否则就是下标。`handlers[0](arg)` 先取下标再调用也可以。

## 编译成 Java 以后

在生成的 Java 代码里，泛型会被擦除：类型参数变成 `Object`，泛型类在 JVM 上是原始类型，编译器会在需要的地方插入装箱和类型转换。具体规则见[泛型参考（英文）](/en/reference/language/generics)。

导入的 Java 类也能带具体的类型参数，比如 `ArrayList[String]`，见 [JVM 互操作](/guide/jvm-interop)。

## 还没有的

协变和逆变，以及自定义的能力约束，目前都还没有实现。完整列表见[已知限制（英文）](/en/reference/language/known-limitations)。
