# Release validation — Sprig v0.10.0-beta.1

This is the validation authority for the published `v0.10.0-beta.1` snapshot.
Published experimental Beta: compiler **0.10.0-beta.1**, language version
**0.8-dev**, separate JDK **21+**, Apache-2.0. Linux and macOS are
release-supported; Windows remains an experimental, non-blocking preview.
This is not a production-stability or frozen-language promise. It is a new
MINOR under the [release and versioning policy](release-policy.md): the status
of a sprig-http response changed its type, and sprig-web refuses a request
body over 1 MiB unless the application sets another limit.

## Published artifact

- [GitHub prerelease](https://github.com/ColinHouse/Sprig/releases/tag/v0.10.0-beta.1),
  published **2026-12-08 15:31:44 UTC**.
- Tag `v0.10.0-beta.1` targets `4f69a5d267a2a7a83b7e38b378d5ef57cb7c91b7`,
  the merge commit of #303. The published tag has not been moved.
- ZIP: [`sprig-v0.10.0-beta.1-jdk.zip`](https://github.com/ColinHouse/Sprig/releases/download/v0.10.0-beta.1/sprig-v0.10.0-beta.1-jdk.zip),
  **7,015,375 bytes**.
- SHA-256: `b0c0213f5a2903ff24d5686acaa00b6a3ab2e549559c5edd8c675f97b19fc187`.
  A fresh download matched both the GitHub asset digest and the published
  [`.sha256` file](https://github.com/ColinHouse/Sprig/releases/download/v0.10.0-beta.1/sprig-v0.10.0-beta.1-jdk.zip.sha256).
- Release workflow [run 48088486531](https://github.com/ColinHouse/Sprig/actions/runs/48088486531)
  completed successfully on the tagged commit.

## Verification evidence

| Evidence | Result |
|---|---|
| Before the tag | The preparation commit passed `./scripts/verify.sh`, the SDK archive check and the Loom build of the Fabric starter (#303). In a clean checkout of the merge commit, the build reported `releaseStatus` `prerelease; v0.10.0-beta.1`, and `SPRIG_PACKAGE_VERSION=v0.10.0-beta.1 python3 scripts/package-alpha.py` followed by `python3 scripts/check-sdk-archive.py --archive` passed. |
| Tagged-source packaging | The release workflow's `package` job completed successfully. See the workflow run for its individual build, test and archive steps. |
| Downloaded ZIP smoke matrix | All four release jobs passed: Ubuntu and macOS, each with JDK 21 and JDK 26. These jobs test the downloaded SDK, not only the source checkout. |
| Publication | The release job passed; the public prerelease contains the ZIP and its checksum asset. |
| Local onboarding, 2026-12-08 | A fresh official ZIP was downloaded, its SHA-256 verified, and extracted in a temporary directory on macOS with JDK 26.0.1. `sprig version` printed `sprig-compiler 0.10.0-beta.1`; `sprig doctor --json` reported `jdkMinimum: 21` and `javacAvailable: true`. `sprig init hello`, `sprig resolve` and `sprig run` each exited 0; the program printed `Hello, Sprig!`. |
| Installed identity | The same extracted SDK's `sprig capabilities --json` reported compiler `0.10.0-beta.1`, language `0.8-dev` and `releaseStatus` `prerelease; v0.10.0-beta.1`. |
| The equality fix | With the same extracted SDK, a program that compares `xs[0] == ys[0]` for two lists that each hold `1000` printed `true`, and `xs[order[i]]` compiled and ran. v0.9.0-beta.1 prints `false` for the first and stops with an internal compiler error on the second. |
| Managed upgrade, 2026-12-08 | In an isolated home directory on the same machine, `install-sprig.sh --version v0.9.0-beta.1` installed the previous release. `sprig upgrade --check` reported v0.10.0-beta.1; `sprig upgrade` switched to it and kept v0.9.0-beta.1; `sprig version` then printed `sprig-compiler 0.10.0-beta.1`. |

The local checks did not run Windows or manually exercise every editor
command. Those results are not inferred from them.

## Scope and limits

The SDK includes the tutorial's 0.8 syntax and standard modules, Java
interoperability, the language server, project/dependency tools, Gradle/JVM
integration and the Fabric starter. See the [release notes](v0.10.0-beta.1.md)
for the fixes, the additions, the incompatible changes and library limits;
query an installed SDK with `sprig capabilities --json` for its actual surface.

Loom built the Fabric starter with this compiler before the tag (#303). No
Minecraft client was started for this release; that check needs Minecraft and
is not part of the release workflow.

Four issues list defects that this release does not fix:
[#294](https://github.com/ColinHouse/Sprig/issues/294),
[#295](https://github.com/ColinHouse/Sprig/issues/295),
[#296](https://github.com/ColinHouse/Sprig/issues/296) and
[#297](https://github.com/ColinHouse/Sprig/issues/297). Each has a table of
which of its items are fixed in this release and which are open.

The [VS Code extension](https://marketplace.visualstudio.com/items?itemName=ColinHouse.sprig-language)
is published separately as `ColinHouse.sprig-language`; its version is
**0.3.1**, independent of the SDK and language versions, and this release
did not publish a new one. The SDK ZIP does not install the extension or a JDK.

Windows remains experimental. Java interoperability is bounded, the compiler
is not self-hosted, and type checking does not prove numerical stability or
application correctness. See [known limitations](../language/known-limitations.md).

## Previous releases

The preceding published SDK's evidence is preserved unchanged in
[validation-v0.9.0-beta.1.md](validation-v0.9.0-beta.1.md); its release notes
are [v0.9.0-beta.1.md](v0.9.0-beta.1.md). Earlier evidence remains in
[validation-v0.8.0-beta.1.md](validation-v0.8.0-beta.1.md) and
[validation-v0.7.1-beta.1.md](validation-v0.7.1-beta.1.md).
