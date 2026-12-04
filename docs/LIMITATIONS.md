# Known limitations

- The repository does not include prebuilt compiler/toolchain packages. Installing Git, JDK, Kotlin, Rust, Node, Python, Clang, SDK components, or language servers requires a configured repository containing Android/bionic builds for the device ABI. The example repository contains shell payloads only; it is not a toolchain repository.
- The shell bootstrap links utilities exposed by Android's system toybox rather than shipping a separate BusyBox binary. Availability varies slightly by Android build. `/system/bin/sh` is the base shell.
- Terminal processes cannot survive Android process death. Their configuration and bounded raw transcript are restored and replayed into a fresh shell; running jobs, environment changes, and process-local state are not resurrected.
- SAF trees are mirrored into app cache for native indexing and Tree-sitter access. Create/rename/delete/move and editor saves write back to the granted tree. Very large external trees need proportionate cache space. External changes made by other apps require reopening the tree; the current watcher is manual-refresh based rather than inotify-based.
- LSP features currently cover initialization, full-document synchronization, diagnostics, and go-to-definition. Completion, rename, and code actions are not yet exposed in the UI.
- Multi-cursor insertion and cursor navigation are implemented; multi-cursor selection and rectangular selections are not a full replacement for every VS Code mouse gesture.
- Git uses an installed bionic-compatible `git` executable. Authentication is delegated to that process and its credential configuration; there is no embedded credential vault.
- Split editors, multiple terminal tabs, and one split terminal pane are available. Arbitrary nested pane layouts are not supported in this release.
- Motion includes spring sidebar/panel transitions, palette blur/scale, native caret behavior, and scroll fling. Shared-element editor transitions and minimap-specific animations are not implemented.
- SDK detection and install actions use configured Dango packages; there is no direct Google SDK repository downloader or component license workflow in the app.
- Reproducibility requires identical SDK/NDK versions. APK signing and ZIP metadata must be normalized as described in `docs/REPRODUCIBLE_BUILDS.md`; signing keys are intentionally not included.
