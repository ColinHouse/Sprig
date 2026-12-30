# sprig-cli

An experimental Sprig module for declarative CLI option parsing and stable
usage text. It does not interpret shell strings or guess value types.

```toml
[[dependency]]
name = "cli"
path = "../../libraries/sprig-cli"
```

Define `OptionSpec(name, short_name, kind, description)` values, where `kind` is
`OptionKind.FLAG` or `OptionKind.VALUE`, and pass them, with
`process.arguments()` (after `import "@std/process.spr" as process`), to
`cli.parse(arguments, specs)`. A parsed result
exposes the methods `value(name) -> String? throws Error` and
`flag(name) -> Bool throws Error` and the field `positionals: List[String]`.
The closed `OptionValue` variant distinguishes
flags from values. Long flags (`--verbose`), short flags (`-v`), separate and
equals values (`--output path`, `--output=path`), positionals, and `--` are
supported. Duplicate, unknown, missing, and malformed arguments fail with an
explicit `Error`. `cli.usage(program, summary, specs)` renders options in the
declared order.

If you type `--ouput`, the error ends with `(did you mean --output?)`.
You get a suggestion only for a unique nearest long name within two edits.

Print `cli.completion("bash", "probe", specs)` to generate a script you can
source in Bash. For Zsh use `"zsh"` and save the result as `_probe` in a
directory on `fpath` before `compinit`. For Fish use `"fish"` and save it
as `~/.config/fish/completions/probe.fish`. Pass the executable name, without
a path. The scripts list long and short options. They leave values to the shell.

See the multi-file [json-select example](../../examples/json_select/README.md)
and `python3 tests/cli_library/check_cli_library.py`.
