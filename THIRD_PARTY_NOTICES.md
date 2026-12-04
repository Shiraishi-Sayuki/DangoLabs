# Third-party notices

DangoLabs source code is distributed under GPL-3.0-only, as recorded in `LICENSE` and the Cargo workspace metadata.

Bundled fonts are not generated project assets and are not relicensed under GPL:

- **JetBrains Mono**, copyright 2020 The JetBrains Mono Project Authors. SIL Open Font License 1.1. Upstream: <https://github.com/JetBrains/JetBrainsMono>. Full license: `app/src/main/assets/fonts/JetBrainsMono-OFL.txt`.
- **Fira Code**, copyright 2014 The Fira Code Project Authors. SIL Open Font License 1.1. Upstream: <https://github.com/tonsky/FiraCode>. Full license: `app/src/main/assets/fonts/FiraCode-LICENSE.txt`.

Rust and Android library dependencies retain their upstream licenses. Tree-sitter grammars are linked from their pinned crates or revisions in `core/crates/editor/Cargo.toml`; the Cargo lockfile records exact transitive package checksums. Gradle module metadata and the versions in `app/build.gradle.kts` identify Android dependencies.
