# VS Code extension

The extension helps you write Sprig in VS Code with:

- syntax highlighting
- errors as you type
- quick fixes
- formatting
- an outline
- hover information
- completion
- parameter hints and semantic highlighting
- go-to-definition, find references and rename
- snippets
- a Testing view
- one-command runs and a view of the generated Java

Types, signatures and errors all come from the `sprig` command you installed; the extension doesn't do any type checking of its own. When that compiler has the [language server](/en/guide/tooling#language-server), `sprig lsp`, the extension starts it and gets everything above from it.

The extension is available on the [Visual Studio Marketplace](https://marketplace.visualstudio.com/items?itemName=ColinHouse.sprig-language) as `ColinHouse.sprig-language`. It does not include the Sprig SDK; install that separately.

## Installing

Search for **Sprig** in VS Code's Extensions view, check that the publisher is **ColinHouse**, and install it. Or run:

```sh
code --install-extension ColinHouse.sprig-language
```

### Package from source (optional)

Packaging is needed only for extension development or local modifications. In the repository's `editors/vscode/` directory, run:

```sh
npm ci
npm run package
code --install-extension dist/sprig-language-0.3.1.vsix
```

Alternatively, choose `…` → **Install from VSIX…** in the Extensions view and select the generated VSIX.

### Configure the compiler

Highlighting, the outline and snippets work right away, without Java or the compiler.

Everything else needs JDK 21+ and the [Sprig SDK](/en/guide/getting-started). Then set **Sprig: Compiler Path** (`sprig.compilerPath`) to the SDK's `bin/sprig` (`bin\sprig.cmd` on Windows). If you don't set it, the extension looks for `sprig` on your `PATH` first, then searches parent directories for a `bin/sprig` built from source. The Testing view needs compiler v0.5.0-beta.1 or newer.

In a trusted workspace the extension starts `sprig lsp` automatically. Turn off `sprig.languageServer.enabled` in Settings to use individual compiler commands.

## While you write

| Feature | Language server on | Language server off |
|---|---|---|
| Errors | Shown as you type, in the Problems panel. An error inside an imported file shows on its `import` line | Shown when you save |
| Quick fixes | Use the lightbulb to add missing `match` statement branches, add a missing `@std` import or remove an unused import | Not available |
| Hover | Any name: its declaration and type, including local variables and parameters, plus the comment above it | Keywords, `JavaClass.method`, `module.function` and your top-level declarations, from the saved file |
| Completion | Type a dot to see members. Inside a constructor, see the fields you still need. Elsewhere, see names in scope and keywords | Keywords, declarations in this file, imports and members of Java classes, modules, enums and top-level variables |
| Go to Definition (F12) | Any name, across files | Import paths, `module.member` and declarations in the same file |
| Find References (Shift+F12) | Uses of a declaration; warns when the 200-file analysis limit makes results incomplete | Not available |
| Parameter hints | When provided by the compiler: `(` and `,` show Sprig functions, methods, named constructor parameters and Java overload candidates, with the active parameter; no closing parenthesis is required | Not available |
| Semantic highlighting | When provided by the compiler: resolved types, functions, methods, fields, parameters and variables, using the current theme | Lexical highlighting only |
| Rename (F2) | Locals, parameters and declarations within one project, including unopened source files | Not available |
| Formatting | **Format Document** (Shift+Alt+F) runs `sprig fmt`. To format on every save, turn on VS Code's `editor.formatOnSave` | The same |
| Outline | The Outline view and the breadcrumbs list functions, classes, variants, enums, fields, methods and top-level variables | The same |

In both cases, hovering over a keyword shows its `sprig help` text, **Go to Symbol in Workspace** searches all your files, and clicking an error code opens the diagnostic code reference. For snippets, type a prefix such as `func`, `class`, `variant`, `match`, `ifnn`, `try` or `importj` and press Tab.

Nested calls and commas inside strings do not advance the outer call's active parameter; named constructor fields can be written out of order. Java parameter names missing from bytecode use `arg0`, `arg1`, etc. Java candidates are not ranked by argument types, and Sprig generics display their written type parameters; built-in functions and native string/collection methods have no parameter signatures yet. Unrelated syntax errors can still prevent a hint. Syntax or name-resolution failures clear semantic tokens and leave lexical highlighting available.

## Try a quick fix

Create `main.spr` and paste this example. The program sets the state to busy, but the `match` only handles the ready state.

<<< @/snippets/guide/editor_missing_case.spr

1. Put the cursor on the underline at `match`. Click the lightbulb and choose **Add all missing match cases**.
2. Save and run `sprig run main.spr`. The file passes the checker. When the program reaches the new branch, the assertion reports `not handled: Status.Busy`.
3. Replace `assert(...)` in that branch with `print("busy")`. Save and run again to see `busy`.

This fix adds branches to a `match` statement. In a `return match …` expression each branch must produce a value, so you supply the missing branches yourself.

## Commands

Open a `.spr` file and use these from the Command Palette, the editor's context menu or the **Sprig** status entry:

| Command | What it does |
|---|---|
| **Sprig: Check** | Checks the current file |
| **Sprig: Run** | Compiles and runs the file and shows the output when it finishes |
| **Sprig: Run in Terminal** | Runs it in a terminal, for servers and programs that read input |
| **Sprig: Run Tests** | Runs the current project's tests and shows the results in the Testing view |
| **Sprig: Build** | Generates Java and compiles it with javac |
| **Sprig: Show Generated Java** | Checks, generates Java and opens it alongside, without javac |
| **Sprig: Resolve Dependencies** | Runs `sprig resolve` for the current project |
| **Sprig: New Project** | Pick a folder and a name; creates the project and its lock file |
| **Sprig: Explain Diagnostic** | Explains an error code on a formatted page; also available from the lightbulb next to an error |
| **Sprig: Show Help Topic** | Shows a `sprig help` topic on a formatted page |
| **Sprig: Show Capabilities** | Shows the installed compiler's feature list |
| **Sprig: Restart Language Server** | Starts the language server again, for example after you rebuild the compiler |
| **Sprig: Open Documentation** | Opens the Sprig website |
| **Sprig: Show Actions** | Lets you pick any of the commands above |

The **Sprig** status entry lives in the status bar's language status area (the `{}` icon). It shows the compiler version, whether the language server is running and, inside a project, whether the lock file is current, stale or missing.

- **Saved files only.** Commands work on the saved version of the current file, with the nearest project root as the working directory. Save your changed project files before you run.
- **No automatic downloads.** If the lock file is missing or out of date, the extension tells you. `sprig resolve` only runs when you choose **Resolve Dependencies** or **New Project**.
- **Limits on Run.** **Sprig: Run** is for programs that finish quickly and don't read input. It provides no standard input and shows the output once the program ends, with a default limit of 120 seconds and 8 MB of output. You can change the time limit with `sprig.commandTimeoutSeconds`. For servers and programs that read input, use **Sprig: Run in Terminal**, which has none of these limits; stop it with Ctrl+C or by closing the terminal.

## The Testing view

In a project with a `sprig.toml`, every `.spr` file under `tests/` shows up in VS Code's Testing view. You can run one file or the whole project.

- A failing test shows the reason, the source location of the error and the program's output.
- Files under `tests/compile_fail/` are supposed to fail to compile, with the expected error codes in a `.expect.toml` file next to each one.
- Each run is limited by `sprig.testTimeoutSeconds`, 600 seconds by default.

## Limitations

- F2 on a field updates the labels in constructor calls as well. An incomplete project scan, including one that reaches the 200-file limit, blocks a project rename. Check Java callers and other projects yourself when you rename a public declaration.
- Without the language server, the outline and Go to Definition find declarations by name, member completion doesn't cover local variables or parameters, and hover information follows the saved file.
- Code with syntax errors can't be formatted.
- In Restricted Mode (an untrusted workspace) you get highlighting, the outline, snippets and keyword completion only. The language server, checking, running, formatting, hover information and tests require a trusted workspace.
- Linux and macOS are supported. Windows is a preview.
- With Remote SSH or containers, the SDK and JDK have to be installed on the remote side. Browser-based VS Code and virtual file systems aren't supported.

The [extension README](https://github.com/ColinHouse/Sprig/blob/main/editors/vscode/README.md) covers configuration, development and limitations in full.
