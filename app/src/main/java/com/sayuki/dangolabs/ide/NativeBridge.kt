package com.sayuki.dangolabs.ide

/** Blocking native API. Callers dispatch blocking work off the main thread. */
object NativeBridge {
    init {
        System.loadLibrary("dango_jni")
    }

    @JvmStatic external fun editorOpen(path: String, initialText: String): Long
    @JvmStatic external fun editorClose(handle: Long)
    @JvmStatic external fun editorText(handle: Long): String
    @JvmStatic external fun editorLineCount(handle: Long): Int
    @JvmStatic external fun editorLine(handle: Long, line: Int): String
    @JvmStatic external fun editorReplace(handle: Long, start: Int, end: Int, text: String): Long
    @JvmStatic external fun editorUndo(handle: Long): Long
    @JvmStatic external fun editorRedo(handle: Long): Long
    @JvmStatic external fun editorRevision(handle: Long): Long
    @JvmStatic external fun editorSearch(handle: Long, pattern: String, regex: Boolean, caseSensitive: Boolean): IntArray
    @JvmStatic external fun editorHighlight(handle: Long, startLine: Int, endLine: Int): String
    @JvmStatic external fun editorMatchingBracket(handle: Long, offset: Int): Int
    @JvmStatic external fun editorFoldableLines(handle: Long): IntArray
    @JvmStatic external fun editorSave(handle: Long): Long
}
