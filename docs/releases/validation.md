# Release validation — Sprig v0.11.0-beta.1

This is the validation authority for the published `v0.11.0-beta.1` snapshot.
The SDK contains compiler **0.11.0-beta.1** for language **0.8-dev**. Use
`language = "0.8"` in projects. You need a separate JDK 21 or newer.
Linux and macOS are supported. Windows remains an experimental preview.

This experimental Beta follows the [versioning policy](release-policy.md).
It adds reserved names and tightens the checks on structural collection
keys. Read the [upgrade notes](v0.11.0-beta.1.md#code-that-can-need-a-change)
before updating an existing project.

## Published SDK

- GitHub published [the prerelease](https://github.com/ColinHouse/Sprig/releases/tag/v0.11.0-beta.1) on **2026-12-30 16:55:41 UTC**.
- Tag `v0.11.0-beta.1` points to `05f8ac8532abc6abc3ede22b1a1793efbfa09746`, the squash merge of
  [#310](https://github.com/ColinHouse/Sprig/pull/310).
- The [SDK archive](https://github.com/ColinHouse/Sprig/releases/download/v0.11.0-beta.1/sprig-v0.11.0-beta.1-jdk.zip) is **7,234,807 bytes**.
  Its SHA-256 is `ad3a10364a4fd4d9274a8a2c3f93ae73ad928ce390142f6d08ac44ad441c2099`. The downloaded ZIP matched both
  [the published checksum](https://github.com/ColinHouse/Sprig/releases/download/v0.11.0-beta.1/sprig-v0.11.0-beta.1-jdk.zip.sha256) and GitHub’s asset digest.
- [Release workflow 52793922527](https://github.com/ColinHouse/Sprig/actions/runs/52793922527)
  built the tagged source, ran the test suite and checked the same downloaded
  archive on Linux and macOS with JDK 21 and 26 before publication.

## What was exercised

| Stage | Evidence |
|---|---|
| Preparation | On macOS arm64 with JDK 26, the local suite ran once. Of 231 gates and cases, one failed on the help entry for `bytes`. After correcting it the affected suite passed all 235 checks. The grammar, executed documentation, editor package, SDK archive and Fabric starter checks passed separately. |
| Pull request | The required Linux and macOS jobs with JDK 21 and 26 and the documentation job passed on the final revision. The merged tree matched the reviewed revision. |
| Windows preview | The separate [tag run](https://github.com/ColinHouse/Sprig/actions/runs/52793922920) reported 225 passes and 6 failures on both JDKs. The failures were in visibility, language server edits, diagnostic edits, shell completions, the debugger and process options. Windows was outside the release matrix. |
| Tag preflight | A clean checkout reported `prerelease; v0.11.0-beta.1`. Packaging with `SPRIG_PACKAGE_VERSION=v0.11.0-beta.1` and checking that ZIP with `scripts/check-sdk-archive.py --archive` passed. |
| Download | In an isolated home on macOS, `sprig doctor --json` found javac. The installed compiler reported `0.11.0-beta.1` and `prerelease; v0.11.0-beta.1`. Running `init`, `resolve` and `run` in a new project printed `Hello, Sprig!`. |
| Examples | The `Data` copy example in the release notes printed `false` then `true`. The bundled Gateboard project resolved and checked offline. |
| Upgrade | In a second isolated home, `sprig upgrade --check` found the new release from `v0.10.0-beta.1`. After `sprig upgrade`, the launcher reported `0.11.0-beta.1` and the previous SDK was still installed. A project made with the old version ran offline without changes to its manifest or lock. |

## Using the published release

These checks used a fresh copy of the published SDK and the current tutorial
sources after the release, including examples added after the tag.

- The isolated tutorial run passed all 543 entries. It ran 387 programs
  and compared their output, built 38 import-only modules, and matched
  expected diagnostic codes in 118 compile-fail examples.
- Checks of the two translations covered the project chapters, 16 CLI
  commands, a local bundle, and the Gateboard walkthrough. The tally page
  accepted one submission, rejected a stale one and isolated a second session.
- A fresh project installed `cli`, `csv`, `http`, `json-codec`, `sqlite` and
  `web` from the public index. Each resolved to the tagged commit above.
  The project ran offline after installation. Re-adding `cli` in an older
  project enabled `cli.completion`.
- The event-stream client stopped after one event when requested. The
  SQLite example stored and read back the bytes `00ff`.

For tests that use Java generics, use default serial execution with this
archive. A parallel run can lose a generic argument and report a false
`SPR-TYPE-RETURN`. The [fix on main](https://github.com/ColinHouse/Sprig/pull/312) and `ui.test_session`
came after publication.

## Scope

The Fabric check built the starter with Loom. It did not start Minecraft.
The SDK does not include a JDK or install the [VS Code extension](https://marketplace.visualstudio.com/items?itemName=ColinHouse.sprig-language).
Version 0.3.1 of that extension has a separate publication process.
For interoperability, concurrency and tooling limits see [known limitations](../language/known-limitations.md).

The preceding release has its own [validation record](validation-v0.10.0-beta.1.md)
and [release notes](v0.10.0-beta.1.md).
