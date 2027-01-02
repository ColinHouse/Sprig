# Executable function contracts

```sprig
func discount(price: Int, amount: Int) -> Int:
    requires price >= 0
    requires amount >= 0
    ensures result >= 0
    ensures result <= price
    return if amount > price: 0 else: price - amount
```

You can pass a coupon worth more than the price. You must pass nonnegative
amounts. In return, `discount` owes you a value between zero and the original
price. The two guarantees still allow an implementation that always returns
zero. Keep examples such as `assert(discount(10, 3) == 7)` to check what
the rule leaves open.

## When each check runs

1. The caller evaluates the arguments and any omitted defaults once. The
   function checks each `requires` in source order before it executes the body.
2. A normal return evaluates its expression once. The function completes
   cleanup, including `finally`, then checks the `ensures` clauses in source
   order. They apply to early returns and to falling off the end of a `Unit`
   function. A thrown error skips the exit checks.
3. The first false clause stops the call with `SPR-RUNTIME-CONTRACT`. The
   violation is a programming error. A Sprig `catch problem: Error` cannot
   recover from it. Use a nullable result or `throws` for an expected failure
   such as a malformed payment file.

Calls from a test, the ordinary launcher, generated Java and a bundled
program all enforce the same checks. There is no release switch to disable
them. The violation includes the function, rule and source location. Only
the test runner adds [limited value previews](../tooling/testing.md#test-a-contract).
Keep literals in rules free of secrets.

## Where a rule can look

Write the clauses at the start of a named function with a body, including
a method or local function. Put generic capability bounds first, then entry
conditions, then exit conditions. Keep statements after all the clauses.

```sprig
generic T:
    func first(values: List[T]) -> T:
        requires T: Equatable
        requires not values.isEmpty()
        ensures result == values[0]
        return values[0]
```

Here `requires T: Equatable` restricts type arguments at compile time.
The next line checks a particular list at runtime. See
[generics](generics.md) for the capability rules.

- Each condition has type `Bool`. You can use parameters, names visible at
  entry and fields. A body-local variable is out of scope. A non-null check
  on an immutable parameter can narrow it for the next clause and the body.
- In an `ensures` clause on a value-returning function, `result` names the
  returned value. A parameter with that name would be ambiguous. Rename it
  before adding the clause. A `Unit` function has no synthetic result. The
  binding ends with the clause. You may use `result` as an ordinary local
  variable in the body.
- Exit conditions see the current contents of mutable objects, including
  changes made by cleanup. They do not take an entry snapshot. To compare
  old and new state, pass immutable data and return an updated value.
- Use operators, field reads, indexes, conditional expressions and built-in
  queries. Examples include `items.size()`, `table.containsKey(key)` and
  `text.isEmpty()`. Numeric checks include
  `value.isFinite()` on a float. The checker rejects mutations, calls to your own
  functions and direct Java calls. It does not infer purity. Short-circuit
  a partial query, for example `xs.isEmpty() or xs[0] >= 0`.
- Spell the keyword with a space before the condition, as in
  `ensures (result >= 0)`. The spelling `ensures(x)` calls a function named
  `ensures`. The word remains available as an identifier.

Check placement and unsupported expressions with `sprig check`. The
diagnostic `SPR-CONTRACT-CLAUSE` points to a misplaced or inadmissible
clause. Type and name errors keep their usual codes. `sprig api` reports
the written rules in each function's `contracts` array, in source order.
The `requires` list for generic capabilities stays separate.

You can [look for counterexamples](../tooling/testing.md#test-a-contract)
without writing a call for each input. A passing search covers the calls
it made. It does not establish the rule for all inputs.

For [small pure functions](../tooling/testing.md#prove-a-small-function),
`sprig prove` checks the written guarantees and overflow for every input in
a restricted model. Runtime checks stay enabled in every build.
