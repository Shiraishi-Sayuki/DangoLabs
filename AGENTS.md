# DangoLabs contributor guide

## Objective

Build DangoLabs as a production-oriented VS Code-style IDE for Android. The application name is **DangoLabs**, the base application ID is `com.sayuki.dangolabs.ide`, and supported devices use API 26+ with target API 35. Required native ABIs are `arm64-v8a` and `x86_64`.

Keep the Android shell thin. Text editing, terminal/PTY handling, and package management belong to the Rust core; Kotlin and Jetpack Compose provide the Android lifecycle, input, rendering, storage, and UI.

## Repository layout

- `app/`: Android application, Compose UI, JNI declarations, resources, and tests.
- `core/crates/editor/`: Rope text buffer, UTF-16 edits, undo/redo, search, Tree-sitter highlighting, brackets, folds, and atomic saves.
- `core/crates/terminal/`: Real PTY lifecycle, VT100/xterm parsing, snapshots, resize, scrollback, and transcript restore.
- `core/crates/package/`: `dango` CLI, signed repositories, dependency resolution, downloads, and transactional package operations.
- `core/crates/jni/`: Panic-safe JNI exports and opaque handle registries.
- `packages/example-repo/`: Reproducible signed repository example and generator.
- `assets/`: Procedurally generated source artwork.
- `scripts/`: Asset generation and reproducible-build utilities.
- `docs/`: JNI, repository format, reproducibility, and known limitations.

## Required build workflow

Install JDK 17+, Android SDK 35, build-tools 35, NDK 27.0.12077973, Rust through `rustup`, and `cargo-ndk` 3.5.4. The checked-in Rust toolchain selects 1.90.0.

Set `sdk.dir` and `ndk.dir` in `local.properties`, or use `ANDROID_HOME` and `ANDROID_NDK_HOME`. Do not commit `local.properties`.

```sh
cargo install cargo-ndk --version 3.5.4 --locked
./gradlew assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The debug application ID adds `.debug`. Both native ABIs must be built by the normal Gradle command; do not introduce host-only prebuilt substitutes.

For release builds:

```sh
./gradlew assembleRelease -PreleaseRust
```

Copy `release-signing.properties.example` for local signing. Never commit credentials or signing keys.

## Verification

Run the narrowest check covering a change, then run affected tests before committing:

```sh
cargo fmt --all -- --check
cargo test --workspace
./gradlew testDebugUnitTest
./gradlew compileDebugAndroidTestKotlin
./gradlew lintDebug
./gradlew assembleDebug
```

Run instrumented tests on an API 26+ device when available:

```sh
./gradlew connectedDebugAndroidTest
```

If Gradle's device compatibility filter cannot use a slowly booting emulator, install the app and test APKs and invoke `AndroidJUnitRunner` directly. Never report an instrumented test as executed merely because it compiled.

Package changes should also exercise the signed example repository:

```sh
./packages/example-repo/build.sh
cargo run -p dango-package --bin dango -- --help
```

The example generator must remain deterministic. Native package changes should be checked on Android/bionic, not only the glibc host.

## Rust invariants

- No placeholders, `TODO`, `unimplemented!()`, fake successes, or production `unwrap()`.
- Use structured errors with actionable path/operation context. Do not suppress failures to make a feature appear complete.
- Keep Android targets on bionic. Do not assume glibc binaries or host paths work on a device.
- Do not allocate or copy whole documents/files when a bounded or incremental implementation is practical.
- Run blocking work off Android's main thread.
- Unit-test Unicode boundaries, filesystem safety, rollback, resolver conflicts, PTY behavior, and other consumer-visible edge cases.

### Editor

All JNI editor offsets are UTF-16 code units, matching Kotlin/Android. Reject offsets outside the document or inside a surrogate pair. Never split a CRLF pair accidentally when removing a line terminator. Preserve rope editing semantics and undo/redo history. Save through a temporary file in the destination directory followed by atomic rename.

Tree-sitter language selection comes from the actual file extension. Do not substitute an unrelated grammar or silently claim highlighting when a parser failed.

### JNI

Handles are opaque non-zero IDs owned by Rust registries. Each handle has one owner and must be closed exactly once after concurrent users stop. Do not expose raw pointers or global mutable editor objects.

Catch panics at every JNI boundary; never unwind into the JVM. Convert malformed input and closed handles to Java exceptions. Keep `NativeBridge.kt`, `Bridges.kt`, `docs/JNI_CONTRACT.md`, and Rust export names synchronized.

### Terminal

Use a real PTY and direct argv execution, not a fake command box or shell-string interpolation. Manage reader threads, child termination, and reaping on close. Preserve true-color/style cells, dimensions, cursor state, and bounded transcript data.

Process death cannot restore running processes. Restore configuration and replay bounded transcripts into a fresh process without claiming that jobs or process-local environment survived.

### Packages

Repository indexes require Ed25519 signature verification with a pinned public key. Archives require SHA-256 verification before extraction. Never treat a hash as a signature.

Reject absolute paths, traversal, links, and manager-owned `.dango` paths. Install into `$PREFIX` transactionally, back up replaced/removed files, and restore filesystem state on failure. Keep installed metadata atomic and dependency constraints consistent across the complete graph. Append resumed downloads only after HTTP `206 Partial Content`; restart on `200`.

## Android invariants

- Keep native and blocking filesystem/process/network work on `Dispatchers.IO`.
- Preserve state across configuration changes, process death, and background restrictions. Do not block shutdown on PTY operations.
- Respect minSdk 26 directly or with explicit API guards/desugaring. Material You requires API 31 guards.
- SAF edits must write back to the granted `DocumentFile` tree; cache mirrors alone are not persistence.
- Respect the system reduce-motion setting and the in-app setting.
- Every visible control must perform its advertised action. Do not add empty click handlers, fake progress, static sample output, or fabricated SDK/language-server detection.
- Preserve true-color terminal cells, hardware/soft keyboard input, touch selection, and adaptive layouts when refactoring.
- Generated assets must remain reproducible. Keep bundled font licenses and `THIRD_PARTY_NOTICES.md` current.

## Change discipline

- Prefer existing patterns and boring, maintainable designs. Remove obsolete duplicate implementations rather than maintaining parallel bridges or UI stacks.
- Update documentation and known limitations when behavior changes. Never conceal an incomplete feature by deleting its limitation entry.
- New tests must exercise behavior, not source text, wiring, or trivial defaults.
- Use the selective `commit` workflow so unrelated user/staged changes are excluded. `PROJECT.md`, `local.properties`, build outputs, and other agents' changes are not automatically part of a feature commit.
- Do not claim the full project objective is complete while `docs/LIMITATIONS.md` contains remaining feature gaps.
