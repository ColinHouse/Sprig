# If expressions

```sprig
let counts = [0, 2, 1]
let title = if counts.isEmpty(): "No data" else: "Results"
let labels = counts.map(fn(n) => if n == 1: "item" else: "items")
print(title)    # Results
print(labels)   # [items, items, item]
```

Use `if condition: value else: other` to choose between two values. The short
form is on `main`. In v0.11.0-beta.1 use the indented form below, with
explicit parameter types for lambdas.

## Choosing a layout

The short form fits in an argument, a list or map literal, or a lambda.
Start each value on the same line as its colon. Inside parentheses, brackets
or braces the usual line wrapping rules apply. Put parentheses around a
choice used as an operand, the condition of another `if` or a value of another short choice.

```sprig
let sent = true
let retry = false
let attempts = 2 + (if retry: 1 else: 0)
print(if sent: "sent" else: (if retry: "queued" else: "failed"))
```

Indent the values when you need `elif` or want more room. Each branch
holds one expression. Align `elif` and `else` with the line that introduced
the choice. Keep the same layout for all the branches.

```sprig
func label(count: Int) -> String:
    return if count == 1:
        "item"
    elif count < 10:
        "a few items"
    else:
        "many items"

print([1, 2, 30].map(label))
```

You can use the indented form wherever an expression `match` fits, including
a binding or assignment, a field default, a `return`, a `throw`, a lambda
body or a branch of another indented expression. Inside grouping delimiters,
line breaks do not create indentation blocks. Use a short choice there, or
bind the value to a `let` or pass a named function as above.

Both forms require `else`. A missing `else` gives `SPR-SYNTAX-ERROR`
("An if expression needs an else branch"). While you write the last branch,
the checker uses the branches you have and keeps checking the rest of the
program. Hover, navigation and completion keep working in the editor.

An `if` that begins a statement always takes an indented body and can omit
`else`. Use it to run statements or perform work that returns `Unit`.
Sprig rejects `a if c else b` and `c ? a : b`.

## Types and evaluation

Conditions must be `Bool` (`SPR-TYPE-CONDITION`); there is no truthiness.
Narrowing is exactly the `if` statement's, so rewriting one form as the other
never changes what type-checks. A branch sees its own condition true and every
earlier condition false. The `else` sees every condition false. After `if value == null:`, an `elif value > 100:` branch and
the `else` use `value` as non-null. A name declared `T?` may still be compared
with `null` while it is narrowed (`elif value != null and value > 100:`); the
check is redundant and accepted. Immutable bindings narrow, and so does a
local `var` (no assignment can occur inside an expression); a module-level
`var` and a field do not.

Result typing is the expression-match typing. An expected type (an annotation,
an assignment target, a return type or a lambda's expected result) checks every
branch using ordinary Sprig assignability, including contextual numeric
literals. A `String` target's `+=` joins its value instead, so an `if` or
`match` expression there has its own type, as `label += 2` joins an `Int`.
Without context, the first non-null branch establishes the type;
other non-null branches must be assignable to it (`SPR-TYPE-MISMATCH`, or the
specific null, numeric and callable codes). Two cases of one variant therefore
need the variant on the target: `let shape: Shape = if ...`. Null branches make
that type nullable under ordinary `T?` rules. All-null results require an
annotation (`SPR-TYPE-INFER`). There is no common-supertype/union inference and
no new numeric promotion. A branch without a value (`Unit`) is rejected
(`SPR-TYPE-UNIT`): use an `if` statement for side-effect-only branching.

Conditions are evaluated in source order, each at most once, until one is
true; only the chosen branch is evaluated, after its condition. Branches that
are not chosen never run, so they cannot fail. Throws propagate from every
condition and branch conservatively, as for a call written in that position.

Java generation emits a Java conditional expression, nested for each `elif`.
Every branch is first converted to the Java type of the Sprig result, so both
operands of each `?:` have that one type: Java's rules for mixed operands,
which promote numbers and unbox an `Integer` or `Long` (throwing on `null`),
never apply. No closures or temporaries are introduced. A chain of more than
64 conditions is emitted as a Java switch expression over one block, where each
condition is an `if` that yields its branch's value: javac parses a nested
conditional recursively and overflows at about 1,500 levels, while the block
form has no depth, the same evaluation order and the same conversions.
