# First-party libraries

`libraries/` contains first-party Sprig ecosystem packages. A package may be
pure Sprig, Sprig with a Java kernel, or host-tooling integration. Read the
package guide before adding a dependency; examples progress from the standard
library through application packages.

## Application building blocks

| Package | Purpose |
|---|---|
| [`sprig-reconcile`](sprig-reconcile/README.md) | Compare two tables by key, review differences locally and reuse the saved rules in a script. Use a path dependency and a compiler built from this checkout. |
| [`sprig-csv`](sprig-csv/README.md) | Text-only CSV tables with explicit delimiters and headers, UTF-8 files and contextual errors. |
| [`sprig-cli`](sprig-cli/README.md) | Explicit command-line option parsing and usage text. |
| [`sprig-json-codec`](sprig-json-codec/README.md) | Path-aware JSON decoding and encoding over `@std/json`. The implementation is the bundled `@std/json_codec.spr`; the package reexports it for existing dependents. |
| [`sprig-http`](sprig-http/README.md) | HTTP text, bytes, line streams and server-sent events. |

## Persistence and server integration

| Package | Purpose |
|---|---|
| [`sprig-sqlite`](sprig-sqlite/README.md) | Typed SQLite access with explicit SQL and transactions. |
| [`sprig-ui`](sprig-ui/README.md) | Typed local browser tools with a Sprig model and event handlers. |
| [`sprig-web`](sprig-web/README.md) | HTTP handlers, forms, event streams and explicit OpenAPI metadata. |

## Host build integration

| Component | Purpose |
|---|---|
| [`sprig-gradle`](sprig-gradle/README.md) | Java Gradle plugin for classpaths, bridge compilation, generated/runtime sources and Sprig tests. |
| [`sprig-fabric`](sprig-fabric/README.md) | Small Fabric/Loom starter using the SDK-bundled Gradle plugin. |

Packages are source distributions reached by path or Git. The repository's
`registry/` directory is the default package registry: `sprig search` lists
released libraries and `sprig add NAME` adds one as a Git dependency at its
released tag. Use Maven coordinates for third-party JVM dependencies.
The v0.11.0-beta.1 SDK includes the released first-party packages and their documented
examples. They remain experimental Beta APIs; check each package guide and the
installed SDK's capabilities before adopting them.

The public index has six packages at `0.11.0-beta.1`. In your project,
run `sprig add cli`, `sprig add csv`, `sprig add http`, `sprig add json-codec`,
`sprig add sqlite` or `sprig add web` for the ones you need. See the
[CSV example](../examples/csv/README.md) for a complete project.
[`sprig-ui`](sprig-ui/README.md) ships with the SDK. Add it by path.
