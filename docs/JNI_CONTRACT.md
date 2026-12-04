# Rust/JNI contract

All native calls are blocking and must be invoked from Kotlin worker threads, never Android's main thread. Handles are opaque non-zero pointers owned by Rust. `close` is idempotent only when the caller guarantees no concurrent use; each handle has exactly one owner. Native exceptions are surfaced as `IllegalStateException` for invalid handles/operations and `IllegalArgumentException` for malformed input.

Editor offsets are **UTF-16 code-unit offsets**, matching Kotlin/Android. Rust converts them to rope character offsets without splitting surrogate pairs. Search match offsets are UTF-16. Tabs in text are never expanded by the core.

```kotlin
object NativeBridge {
    init { System.loadLibrary("dango_jni") }
    external fun editorOpen(path: String, initialText: String): Long
    external fun editorClose(handle: Long)
    external fun editorText(handle: Long): String
    external fun editorLineCount(handle: Long): Int
    external fun editorLine(handle: Long, line: Int): String // no line terminator
    external fun editorReplace(handle: Long, start: Int, end: Int, text: String): Long // revision
    external fun editorUndo(handle: Long): Long // revision, -1 if unavailable
    external fun editorRedo(handle: Long): Long
    external fun editorRevision(handle: Long): Long
    external fun editorSearch(handle: Long, pattern: String, regex: Boolean, caseSensitive: Boolean): IntArray // flattened start,end
    external fun editorHighlight(handle: Long, startLine: Int, endLine: Int): String // JSON HighlightSpan[]
    external fun editorMatchingBracket(handle: Long, offset: Int): Int // UTF-16 offset or -1
    external fun editorFoldableLines(handle: Long): IntArray // zero-based line numbers
    external fun editorSave(handle: Long): Long
}
```

`HighlightSpan` JSON fields: `start` and `end` (absolute UTF-16 offsets), `kind` (`keyword`, `string`, `comment`, `number`, `type`, `function`, `property`, `operator`, `punctuation`, `variable`, `tag`, `attribute`). Highlighting never changes text semantics and is best-effort when a grammar is unavailable.

Native terminals and package operations use separate opaque handles; their public Kotlin APIs are defined alongside their implementations. No native global mutable editor state is exposed.
