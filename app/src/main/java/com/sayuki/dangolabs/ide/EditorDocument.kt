package com.sayuki.dangolabs.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID

class EditorDocument(
    val id: String = UUID.randomUUID().toString(),
    val path: String,
    initialText: String,
    initialNativeText: String = initialText,
    private val afterSave: (suspend () -> Unit)? = null,
) {
    private val mutex = Mutex()
    private var handle = 0L
    private var nativeText = initialNativeText
    private var closed = false
    private var editVersion = 0L

    var text by mutableStateOf(TextFieldValue(initialText))
        private set
    var revision by mutableStateOf(0L)
        private set
    var dirty by mutableStateOf(false)
        private set
    var highlights by mutableStateOf<List<HighlightSpan>>(emptyList())
        private set
    var foldableLines by mutableStateOf<IntArray>(IntArray(0))
        private set
    var error by mutableStateOf<String?>(null)
    val name: String get() = path.substringAfterLast('/').ifEmpty { "Untitled" }

    suspend fun open() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (handle == 0L) {
                handle = NativeBridge.editorOpen(path, nativeText)
                revision = NativeBridge.editorRevision(handle)
                refreshSyntaxLocked()
            }
        }
    }

    suspend fun update(value: TextFieldValue) {
        val wasDirty = dirty
        val version = ++editVersion
        val adjustedValue = normalizeCrlfEdit(text.text, value)
        text = adjustedValue
        dirty = true
        var applied = false
        try {
            // Acquisition order is the UI mutation order. Holding the lock across
            // the dispatcher hop keeps rapid IME edits from reaching Rust out of order.
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    checkOpenLocked()
                    val current = nativeText
                    val replacement = adjustedValue.text
                    var prefix = 0
                    val maxPrefix = minOf(current.length, replacement.length)
                    while (prefix < maxPrefix && current[prefix] == replacement[prefix]) prefix++
                    if (prefix > 0 && current.getOrNull(prefix - 1)?.isHighSurrogate() == true && replacement.getOrNull(prefix)?.isLowSurrogate() == true) prefix--
                    var suffix = 0
                    while (suffix < current.length - prefix && suffix < replacement.length - prefix && current[current.lastIndex - suffix] == replacement[replacement.lastIndex - suffix]) suffix++
                    if (suffix > 0 && current.getOrNull(current.length - suffix)?.isLowSurrogate() == true && replacement.getOrNull(replacement.length - suffix - 1)?.isHighSurrogate() == true) suffix--
                    val oldEnd = current.length - suffix
                    val newEnd = replacement.length - suffix
                    revision = NativeBridge.editorReplace(handle, prefix, oldEnd, replacement.substring(prefix, newEnd))
                    nativeText = replacement
                    applied = true
                    refreshSyntaxLocked()
                }
            }
        } catch (failure: Throwable) {
            if (!applied && editVersion == version) {
                text = TextFieldValue(
                    nativeText,
                    TextRange(
                        adjustedValue.selection.start.coerceIn(0, nativeText.length),
                        adjustedValue.selection.end.coerceIn(0, nativeText.length),
                    ),
                )
                dirty = wasDirty
            }
            throw failure
        }
    }

    fun setSelection(selection: TextRange) {
        text = text.copy(selection = selection)
    }

    suspend fun replaceRange(start: Int, end: Int, replacement: String) {
        val current = text.text
        require(start >= 0 && end >= start && end <= current.length) { "Invalid replacement range" }
        val updated = current.replaceRange(start, end, replacement)
        val cursor = start + replacement.length
        update(TextFieldValue(updated, TextRange(cursor)))
    }

    suspend fun undo() = restoreHistory(false)
    suspend fun redo() = restoreHistory(true)

    private suspend fun restoreHistory(redo: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpenLocked()
            val next = if (redo) NativeBridge.editorRedo(handle) else NativeBridge.editorUndo(handle)
            if (next >= 0) {
                nativeText = NativeBridge.editorText(handle)
                text = TextFieldValue(nativeText, TextRange(text.selection.start.coerceIn(0, nativeText.length)))
                revision = next
                editVersion++
                dirty = true
                refreshSyntaxLocked()
            }
        }
    }

    suspend fun save() {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                checkOpenLocked()
                val savingVersion = editVersion
                revision = NativeBridge.editorSave(handle)
                afterSave?.invoke()
                if (editVersion == savingVersion) dirty = false
            }
        }
    }

    suspend fun search(pattern: String, regex: Boolean, caseSensitive: Boolean): List<IntRange> = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpenLocked()
            val values = NativeBridge.editorSearch(handle, pattern, regex, caseSensitive)
            values.toList().chunked(2).map { it[0] until it[1] }
        }
    }

    suspend fun matchingBracket(offset: Int): Int = withContext(Dispatchers.IO) {
        mutex.withLock { if (handle == 0L) -1 else NativeBridge.editorMatchingBracket(handle, offset) }
    }

    suspend fun refreshSyntax() = withContext(Dispatchers.IO) {
        mutex.withLock { if (handle != 0L) refreshSyntaxLocked() }
    }

    private fun refreshSyntaxLocked() {
        val lines = nativeText.count { it == '\n' } + 1
        highlights = runCatching {
            Json.decodeFromString<List<HighlightSpan>>(NativeBridge.editorHighlight(handle, 0, lines))
        }.getOrElse {
            error = it.message
            emptyList()
        }
        foldableLines = NativeBridge.editorFoldableLines(handle)
    }

    private fun checkOpenLocked() {
        check(handle != 0L && !closed) { "Document is closed" }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (handle != 0L && !closed) {
                NativeBridge.editorClose(handle)
                closed = true
                handle = 0L
            }
        }
    }
}

internal fun normalizeCrlfEdit(current: String, value: TextFieldValue): TextFieldValue {
    val replacement = value.text
    var prefix = 0
    while (prefix < minOf(current.length, replacement.length) && current[prefix] == replacement[prefix]) prefix++
    var suffix = 0
    while (suffix < current.length - prefix && suffix < replacement.length - prefix && current[current.lastIndex - suffix] == replacement[replacement.lastIndex - suffix]) suffix++
    var start = prefix
    var end = current.length - suffix
    val inserted = replacement.substring(prefix, replacement.length - suffix)
    var adjusted = false
    if (start == end) {
        if (start > 0 && current[start - 1] == '\r' && current.getOrNull(start) == '\n') {
            start--
            end--
            adjusted = true
        }
    } else {
        if (end > 0 && current[end - 1] == '\r' && current.getOrNull(end) == '\n') {
            end++
            adjusted = true
        }
        if (start > 0 && current[start - 1] == '\r' && current.getOrNull(start) == '\n') {
            start--
            adjusted = true
        }
    }
    if (!adjusted) return value
    return TextFieldValue(
        current.replaceRange(start, end, inserted),
        TextRange(start + inserted.length),
    )
}
