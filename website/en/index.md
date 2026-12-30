---
layout: home
hero:
  name: Sprig
  text: A small JVM language for people and AI
  tagline: Python-like syntax, static types, runs on the JVM. When something is wrong, the compiler tells you where, why, and how to fix it.
  image:
    src: /logo-round.png
    alt: Sprig
  actions:
    - theme: brand
      text: Start the tutorial
      link: /en/tutorial/
    - theme: alt
      text: Install
      link: /en/guide/getting-started
    - theme: alt
      text: GitHub
      link: https://github.com/ColinHouse/Sprig
features:
  - title: Missed cases get caught
    details: Add a case to a type, and every match that forgets it fails to compile instead of failing at runtime.
  - title: Check for null first
    details: A value that can be null is written T?, and you check it before use. Objects returned by Java count too.
  - title: Errors you can act on
    details: Every error has a stable code and an exact location, and many come with a fix hint. Ask for JSON and hand it to your editor or AI assistant.
---

## A first look

<<< @/snippets/home/first_look.spr

Output:

```text
3.14159
7.0
MONDAY
```

Add a `Triangle` to `Shape` later and forget to update `area`, and `sprig check` points straight at it:

```text
SPR-MATCH-NONEXHAUSTIVE [FLOW] main.spr:9:12: Missing case: Shape.Triangle
  hint: Add 'case Shape.Triangle:' (there is no default case)
```

## What you can build

**Give a command-line tool a local interface.** [Gateboard](/en/guide/web-sqlite) compares two test logs. Find a slower check or open a failure to see its output. Try it with the sample data in the SDK, then [build a counter](/en/tutorial/ch25-local-ui) of your own.

- Command-line tools and automation scripts
- JSON and text processing
- Small web services and SQLite apps (see the [examples](/en/examples))
- Programs that use existing Java libraries from Maven
- The game logic of a Minecraft mod (see [Fabric integration](/en/guide/fabric))

## Can I use it yet?

Install JDK 21 or newer and [v0.11.0-beta.1](https://github.com/ColinHouse/Sprig/releases/tag/v0.11.0-beta.1). This experimental release is a good place to try a small tool. Read the [upgrade notes](/en/project/release-status) and [known limitations](/en/reference/language/known-limitations) before starting a long-lived project.

## Up and running in five minutes

You need JDK 21 or newer. Once the [SDK is installed](/en/guide/getting-started):

```bash
sprig init hello
cd hello
sprig resolve
sprig run
```

When you see `Hello, Sprig!`, start the [tutorial](/en/tutorial/). The last two chapters walk you through an expense tracker and a local counter you control from your browser.

## Get involved

- Found a bug, or something feels awkward? [Open an issue](https://github.com/ColinHouse/Sprig/issues).
- Want to contribute code? Read the [contributing guide](/en/project/contributing), then pick an [open issue](https://github.com/ColinHouse/Sprig/issues?q=is%3Aissue+is%3Aopen).
- Code written with an AI assistant is welcome, as long as you've read it and tested it yourself.

[中文](/) · [Apache-2.0](https://github.com/ColinHouse/Sprig/blob/main/LICENSE) · [GitHub](https://github.com/ColinHouse/Sprig)
