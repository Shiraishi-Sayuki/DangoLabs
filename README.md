# DangoLabs

DangoLabs is a native Android IDE with a Rust text/terminal/package core and a Jetpack Compose shell. The application ID is `com.sayuki.dangolabs.ide`; the debug variant adds `.debug`.

## Build

Prerequisites:

- JDK 17+
- Android SDK API 35, build-tools 35, and NDK 27.0.12077973
- Rust via `rustup` (the checked-in toolchain selects 1.90.0)
- `cargo-ndk` 3.5.4

```sh
rustup show
cargo install cargo-ndk --version 3.5.4 --locked
# Set sdk.dir and ndk.dir in local.properties, or use ANDROID_HOME/ANDROID_NDK_HOME.
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Gradle builds `arm64-v8a` and `x86_64` native libraries and the `dango` CLI before packaging. Release builds use `-PreleaseRust`; copy `release-signing.properties.example` to `release-signing.properties` and supply local signing credentials. Never commit that file or signing keys.

Run checks:

```sh
cargo test --workspace
./gradlew testDebugUnitTest
# With a running API 26+ device/emulator:
./gradlew connectedDebugAndroidTest
```

## Architecture

```text
Compose activity bar / explorer / editor / panels / settings
                           │ worker coroutines
                     JNI safe handle registry
          ┌────────────────┼─────────────────┐
          │                │                 │
   dango-editor     dango-terminal      dango-package
   rope + undo      real Unix PTY       signed index + Ed25519
   Tree-sitter      VT100/true color    SHA-256 + semver + rollback
          │                │                 │
      filesystem       child shell       $PREFIX and repository
```

All native calls are blocking and dispatched off Android's main thread. Opaque numeric handles have one owner and are removed on close. Rust catches panics at the JNI boundary and reports Java exceptions; it does not unwind into the JVM. Editor offsets are UTF-16 code units, matching Android.

## Implemented feature map

- Editor: tabs, split editors, rope edits, undo/redo, Unicode-safe regex/literal search and replacement, go-to-line, Tree-sitter grammars for the requested languages, bracket matching, folding projection, multi-cursor insertion, line numbers, minimap, pinch zoom, touch extra keys, configurable hardware shortcuts.
- Terminal: real PTY child shells, multiple tabs and a split pane, xterm-256color/true-color cells, bounded scrollback/transcript, copy/paste, resize, soft/hardware/touch keyboard input, private `$HOME`/`$PREFIX`/`$PATH`, Android toybox links, revision-gated snapshots, cursor/bell effects, and transcript/session restore with fresh processes after process death.
- Packages: `dango install/remove/update/upgrade/search/list/info`, signed indexes, SHA-256 verification, semver dependency backtracking, final-graph/no-downgrade checks, resumable HTTP downloads with byte progress, safe tar extraction, transactional install/remove with rollback, GUI package management, and a deterministic example repository.
- Development: project templates, build runners, compiler problem parsing, real Git CLI operations, and JSON-RPC LSP initialization/diagnostics/definition for rust-analyzer, Kotlin, clangd, pyright and TypeScript.
- Workspace: local file operations and drag/drop, single-pass generation-safe global search, SAF tree import/write-back, persisted settings/tabs/splits/dirty drafts/terminal transcripts, and adaptive compact/tablet layouts with configurable panel/sidebar positions.
- UX: VS Code layout and named themes, VS Code color/token import, JetBrains Mono/Fira Code and custom TTF/OTF fonts, raw `settings.json`, Material You, accent/density/font settings, motion controls, generated adaptive/monochrome branding.

See `docs/JNI_CONTRACT.md`, `docs/REPRODUCIBLE_BUILDS.md`, `docs/LIMITATIONS.md`, and `packages/example-repo/README.md`.

## Assets

`scripts/generate_assets.py` generates the SVG logo and splash artwork. Android vector resources are checked in; JetBrains Mono and Fira Code come from their upstream font repositories and retain their original licenses. File-type glyphs are drawn procedurally in Compose.

## Package repository example

```sh
./packages/example-repo/build.sh
cargo run -p dango-package --bin dango -- --help
```

The example script prints a repository configuration using its public key. The example private key is public test material and must never be reused for a production repository.
