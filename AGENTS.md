# AGENTS.md — working in the Sprig repository

Sprig is an indentation-based, statically typed JVM language implemented by a
Java stage-0 compiler. This file is the operating guide for agents and
contributors who change the repository. It is not a language tutorial.

## Source of truth

| Area | Authoritative file(s) |
|---|---|
| Syntax | `grammar/SprigLexer.g4`, `grammar/SprigParser.g4` |
| Layout (INDENT/DEDENT) | `compiler/src/main/java/sprig/compiler/front/LayoutTokenSource.java` |
| Static semantics | `compiler/src/main/java/sprig/compiler/sem/` |
| Code generation | `compiler/src/main/java/sprig/compiler/gen/` |
| Runtime | `runtime/src/main/java/sprig/runtime/` |
| Gradle/JVM build integration | `libraries/sprig-gradle/` and `libraries/sprig-fabric/` |
| Numeric contract | `docs/language/numeric-semantics.md` |
| Implemented features | `docs/language/feature-status.md` |
| Diagnostic codes | `docs/tooling/diagnostic-codes.md` |
| Language design kit | `docs/history/design-kit/` (retired v0.7 design material; history only) |
| Documentation map | `docs/README.md` (contract vs release vs history) |

If the design kit and the compiler disagree, do not guess: preserve the
disagreement as an explicit issue or document the implemented behavior under
`docs/`. Milestone reports and `docs/history/milestones/` are history, not
current behavior; `docs/README.md` defines the order to trust.

## Query before guessing

After building, use `bin/sprig` (`bin\sprig.cmd` on Windows):
`capabilities --json`, `help <topic> --json`, `api <Java.Class> --json`,
`doctor --json`, and `explain <SPR-CODE> --json`. Query project/dependency
state with `project --json` and `deps --json` inside a project.

## Canonical contributor gate

```bash
./scripts/verify.sh
# Windows: py -3 scripts/verify.py
```

Requires JDK 21+, Python 3.12+, Node.js 20+/npm and Git. It runs portable
build, full compiler/JVM tests (including the ordinary Java Gradle fixture),
independent grammar tests, executed docs and the VitePress production build,
and editor tokenization/CLI/package checks. First use downloads pinned tools/libraries.
Archive smoke, all-OS/JDK CI, checksum and publication gates remain release work.

The workflow rule:

- **While iterating**, run `python3 scripts/test-affected.py` (`--list` shows
  the selection). It maps the changed paths (merge base with `origin/main`,
  plus staged, unstaged and untracked files) to gates through
  `tests/test-map.json`, always adds a smoke set (build plus a handful of
  goldens), and runs them through the same parallel runner as the full gate.
  An unmapped path, or a change to the runner, the build or the map, runs
  everything.
- **Before opening or updating a PR**, run the full `python3 scripts/test.py`.
  It is parallel: `--jobs N` (default CPU count capped at 8, `SPRIG_TEST_JOBS`
  overrides the default, `--jobs 1` is the sequential order for debugging).
  Each gate prints as one block when it finishes; the final record keeps the
  map's order, with the ten slowest gates at the end.
- **CI** keeps running the full gate on every required check.

`tests/test-map.json` is the one inventory of gates. A gate marked `serial`
names why it cannot share the machine (Gradle's plugin build, the tracked
`sprig.lock` files, the in-tree acceptance results). SDK installation tests
use a private `--output-dir` for the archive and can run together.
The serial group runs alone after the parallel group. A failure that appears
only in parallel is a real bug in the test (shared state, a port collision):
find and fix its cause; never add retries. A new suite is added to the map,
with a path rule that selects it, and `tests/test_map/check_test_map.py` keeps
every gate reachable and every named file present.

| Focus | Fast command after build | Evidence |
|---|---|---|
| The gates a change affects | `python3 scripts/test-affected.py` | the selected suites below, plus build and smoke goldens |
| Lexer/layout/parser | `python3 scripts/test-grammar.py` | parser only |
| Types/flow/diagnostics | `python3 scripts/check_cases.py .` | static checking |
| Generation/runtime | `python3 tests/correctness/check_correctness.py` | Java/JVM |
| CLI/JVM query tools | `python3 tests/agent_tooling/check_tooling.py` | subprocess/API fixtures |
| Language server | `python3 tests/lsp/check_lsp.py` | JSON-RPC over stdio against `bin/sprig lsp` |
| Generated packages, a project's own runtime | `python3 tests/project_package/check_project_package.py` | javac and JVM: two projects in one class loader, the runtime goldens on a copied runtime |
| Java code that calls generated code | `python3 tests/java_callers/check_java_callers.py` | javac and JVM: Java drivers that call functions and make objects without a generated `main` |
| Generic Gradle integration | `python3 tests/gradle/check_gradle_plugin.py` | ordinary Java fixture; no Loom/Minecraft dependencies |
| Fabric/Loom integration | `python3 tests/fabric/check_template.py` | explicit host-framework integration test; downloads may be needed |
| Projects/dependencies | `python3 tests/project_deps/check_deps.py` | lock/cache/project behavior |
| Bundles (`build --bundle`) | `python3 tests/bundle/check_bundle.py` | jlink images and launchers run without a JDK on PATH |
| Maven graph/cache | `python3 tests/maven/check_resolver.py` | offline effective-model fixtures |
| Standard modules/showcases | `python3 scripts/test-stdlib.py` / `python3 scripts/test-showcases.py` | real programs on JVM |
| VS Code editor | `python3 scripts/check-editor.py` | actual TextMate/CLI/JVM and VSIX; host tests run separately |
| Docs | `python3 scripts/check-docs.py` | snippet JVM + website |

Generated `build/`, `bin/`, `website/.vitepress/dist/` and
`website/generated/` are not committed. See `CONTRIBUTING.md` for scope and PR rules.
The SDK packages `libraries/sprig-gradle` and the version-pinned
`libraries/sprig-fabric/template`. Its generated `sprig.lock` is intentionally
included even though other project locks are omitted from the SDK archive.

## Rules for language changes

A language feature is not implemented by grammar acceptance alone. A complete
change touches, as applicable:

1. `grammar/*.g4` only if the syntax changes (many features need no grammar
   change; numeric ranges and nullability are examples).
2. Name resolution / type checking / flow analysis in `compiler/.../sem/`.
3. Java generation and, when needed, the runtime in `runtime/`.
4. A stable diagnostic code (`compiler/.../diag/Codes.java` and
   `docs/tooling/diagnostic-codes.md`).
5. Regression tests: `tests/semantics/cases.json` for static errors,
   `tests/runtime/` with golden `.out` for behavior, and `tests/acceptance/` cases
   for independently written checks.
6. Documentation: update `docs/` and, if user-visible, the VitePress pages
   and snippets in `website/`.

## Testing rules

- Do not update a golden `.out` file or weaken an assertion to make a failure
  disappear. First determine whether the source, the expectation or the
  implementation is wrong.
- Distinguish evidence levels when reporting results: parser acceptance,
  static checking, `javac` success, JVM runtime behavior.
- Documented examples are executed by `scripts/internal/verify-doc-snippets.py`; keep
  snippets compiling and their `.out` files current. Every `website/snippets/`
  `.spr` file has an explicit role in `website/snippets/snippets.json`
  (`executable` with an oracle, `import-only`, or `compile-fail` with a
  sibling `.expect.json` naming the expected codes); tutorial programs belong
  there, application programs belong in `examples/`, regression fixtures in
  `tests/`.
- Only claim tests you actually ran.
- Tracked `sprig.lock` files are generated artifacts. Never hand-merge or
  hand-edit a lock conflict: take either complete side, run
  `python3 scripts/refresh-locks.py`, and commit the regenerated result.
  `sprig resolve` output is the only authority, not `ours`/`theirs`.

## Boundaries

- Do not treat `docs/history/design-kit/` as a current contract.
- Do not commit generated code, class files, the ANTLR JAR, local paths,
  credentials or personal configuration.
- `sprig api`, `capabilities`, `doctor`, `lsp` and topic help are available;
  query `capabilities --json` for the checkout's dependency and feature
  support. Packages are published through pull requests to `registry/`, validated
  by `.github/workflows/registry.yml` (`scripts/internal/check-registry-index.py`).
- This milestone does not authorize grammar, type, numeric, nullability,
  generic or effect redesign. Open a `design-required` issue with a motivating
  program before changing those contracts.
- Apache-2.0 and the public repository are established. Do not create a tag,
  release, or deployment claim without a verified release build and owner
  publication decision.
- AI-assisted changes follow `docs/contributing/ai-disclosure.md`: describe significant AI
  assistance and what you verified yourself.

## Release support

Linux/macOS × JDK21/26 and Docs are required. Windows is an experimental
preview. Release tags and manual dispatch run its build, test, grammar, SDK
archive, docs and editor gates. A failure fails the job without blocking PRs. `@std` is a
reserved bundled package; never add a manifest dependency named std.
`build --emit-java-only` performs the static pipeline and writes Java without
javac. Do not claim a development catalog is a published SDK. The SDK and
language version numbers and the release steps follow
`docs/releases/release-policy.md`.

## VS Code adapter

`editors/vscode/` is a TypeScript desktop extension. Highlighting uses the real
lexer contract; compiler semantics remain in Java. Editor features come from
`sprig lsp` through `vscode-languageclient` when the compiler reports
`languageServer`, otherwise from CLI queries; esbuild bundles the extension
into `out/main.js`. Keep editor dependencies and lockfile separate from the
website. Run `npm test` and `npm run package` there; `npm run test:host`
additionally runs a real isolated VS Code Extension Host. Never execute
compiler commands, the language server included, in an untrusted workspace.
Package locally and do not change the compiler version for an editor-only
change. Publishing to the Marketplace and Open VSX is the owner's
`vscode-extension.yml` workflow; agents never publish.
