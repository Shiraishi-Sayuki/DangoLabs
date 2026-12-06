package com.sayuki.dangolabs.ide.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sayuki.dangolabs.ide.EditorDocument
import com.sayuki.dangolabs.ide.IdeViewModel
import com.sayuki.dangolabs.ide.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun EditorTabs(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    Row(Modifier.fillMaxWidth().height(38.dp).background(colors.sidebar).horizontalScroll(rememberScrollState())) {
        model.documents.forEachIndexed { index, document ->
            var menu by remember(document.id) { mutableStateOf(false) }
            var drag by remember(document.id) { mutableStateOf(0f) }
            Box(
                Modifier.width(170.dp).fillMaxHeight().background(if (model.activeDocumentId == document.id) colors.background else colors.sidebar)
                    .border(1.dp, colors.border)
                    .pointerInput(document.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { drag = 0f },
                            onDrag = { change, amount ->
                                change.consume()
                                drag += amount.x
                                if (kotlin.math.abs(drag) > 90) {
                                    val destination = if (drag > 0) index + 1 else index - 1
                                    if (destination in model.documents.indices) {
                                        val moved = model.documents.removeAt(index)
                                        model.documents.add(destination, moved)
                                    }
                                    drag = 0f
                                }
                            },
                        )
                    }
                    .clickable { model.activeDocumentId = document.id },
            ) {
                Text(document.name + if (document.dirty) " •" else "", color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp, end = 52.dp), fontSize = 12.sp)
                IconButton(onClick = { model.requestClose(document) }, Modifier.align(Alignment.CenterEnd).size(30.dp)) {
                    Icon(Icons.Default.Close, "Close ${document.name}", tint = colors.muted)
                }
                IconButton(onClick = { menu = true }, Modifier.align(Alignment.CenterStart).offset(x = 132.dp).size(24.dp)) { Text("⋮", color = colors.muted) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Open to the side") }, onClick = { model.splitDocumentId = document.id; menu = false })
                    DropdownMenuItem(text = { Text("Save") }, onClick = { model.save(document); menu = false })
                    DropdownMenuItem(text = { Text("Close") }, onClick = { model.requestClose(document); menu = false })
                }
            }
        }
    }
}

@Composable
fun EditorPane(model: IdeViewModel, document: EditorDocument, modifier: Modifier = Modifier, secondary: Boolean = false) {
    val colors = LocalIdeColors.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val horizontal = rememberScrollState()
    val focus = remember { FocusRequester() }
    val additionalCursors = remember(document.id) { mutableStateListOf<Int>() }
    val folded = remember(document.id) { mutableStateListOf<Int>() }
    var showFind by remember(document.id) { mutableStateOf(false) }
    var showGoTo by remember(document.id) { mutableStateOf(false) }
    var zoom by remember(document.id) { mutableStateOf(1f) }
    val fontSize = model.settings.fontSize * zoom
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    var matchingBracket by remember { mutableIntStateOf(-1) }
    val font = remember(model.settings.fontFamily, model.settings.customFontPath) {
        when (model.settings.fontFamily) {
            "Fira Code" -> FontFamily(Font(R.font.fira_code))
            "Custom" -> model.settings.customFontPath?.let { path ->
                runCatching { FontFamily(android.graphics.Typeface.createFromFile(path)) }.getOrNull()
            } ?: FontFamily.Monospace
            else -> FontFamily(Font(R.font.jetbrains_mono))
        }
    }
    val numberPaint = remember { android.graphics.Paint().apply { isAntiAlias = true } }
    val transformation = remember(document.text.text, document.highlights, folded.toList(), colors) {
        FoldHighlightTransformation(document.highlights, folded, colors.syntax)
    }
    LaunchedEffect(document.revision, document.text.selection) {
        val cursor = document.text.selection.start
        val exact = document.matchingBracket(cursor)
        matchingBracket = if (exact >= 0) exact else document.matchingBracket((cursor - 1).coerceAtLeast(0))
    }
    Column(modifier.fillMaxSize().background(colors.background)) {
        if (showFind) FindBar(model, document) { showFind = false }
        Row(Modifier.fillMaxWidth().weight(1f)) {
            val lineCount = document.text.text.count { it == '\n' } + 1
            Canvas(Modifier.width(50.dp).height((lineCount * fontSize * 1.55f).dp.coerceAtLeast(200.dp)).verticalScroll(scroll)) {
                val lineHeight = fontSize.sp.toPx() * 1.55f
                val lines = document.text.text.lines()
                numberPaint.color = android.graphics.Color.GRAY
                numberPaint.textSize = fontSize.sp.toPx() * 0.8f
                for (line in lines.indices) {
                    val y = line * lineHeight + fontSize.sp.toPx()
                    drawContext.canvas.nativeCanvas.drawText(
                        (line + 1).toString().padStart(4),
                        4f,
                        y,
                        numberPaint,
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().pointerInput(document.id) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    zoom = (zoom * zoomChange).coerceIn(8f / model.settings.fontSize, 36f / model.settings.fontSize)
                }
            }) {
                BasicTextField(
                    value = document.text,
                    onValueChange = { value ->
                        if (secondary) model.splitDocumentId = document.id else model.activeDocumentId = document.id
                        model.updateWithCursors(document, value, additionalCursors.toList()) { updated ->
                            additionalCursors.clear(); additionalCursors.addAll(updated)
                        }
                    },
                    modifier = Modifier.fillMaxSize().focusRequester(focus).verticalScroll(scroll).horizontalScroll(horizontal)
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when {
                                matchesShortcut(event, model.settings.keybindings["save"] ?: "ctrl+s") -> { model.save(document); true }
                                matchesShortcut(event, model.settings.keybindings["find"] ?: "ctrl+f") -> { showFind = true; true }
                                matchesShortcut(event, model.settings.keybindings["close"] ?: "ctrl+w") -> { model.requestClose(document); true }
                                event.key == Key.Tab && !event.isShiftPressed && !event.isCtrlPressed && !event.isAltPressed -> {
                                    val selection = document.text.selection
                                    model.updateWithCursors(document, TextFieldValue(document.text.text.replaceRange(selection.start, selection.end, "\t"), TextRange(selection.start + 1)), emptyList()) {}
                                    true
                                }
                                matchesShortcut(event, model.settings.keybindings["goToLine"] ?: "ctrl+g") -> { showGoTo = true; true }
                                matchesShortcut(event, if (event.isShiftPressed) model.settings.keybindings["redo"] ?: "ctrl+shift+z" else model.settings.keybindings["undo"] ?: "ctrl+z") -> { scope.launch { if (event.isShiftPressed) document.redo() else document.undo() }; true }
                                matchesShortcut(event, model.settings.keybindings["redo"] ?: "ctrl+y") -> { scope.launch { document.redo() }; true }
                                matchesShortcut(event, model.settings.keybindings["addCursorNext"] ?: "ctrl+d") -> {
                                    val selected = document.text.text.substring(document.text.selection.start, document.text.selection.end)
                                    if (selected.isNotEmpty()) {
                                        val next = document.text.text.indexOf(selected, document.text.selection.end)
                                        if (next >= 0 && !(next > 0 && next < document.text.text.length && document.text.text[next - 1].isHighSurrogate() && document.text.text[next].isLowSurrogate())) {
                                            additionalCursors += next
                                        }
                                    }
                                    true
                                }
                                (matchesShortcut(event, model.settings.keybindings["addCursorBelow"] ?: "alt+shift+down") || matchesShortcut(event, model.settings.keybindings["addCursorAbove"] ?: "alt+shift+up")) -> {
                                    val cursor = document.text.selection.start
                                    val lines = document.text.text.lines()
                                    val before = document.text.text.substring(0, cursor)
                                    val line = before.count { it == '\n' }
                                    val column = cursor - (before.lastIndexOf('\n') + 1)
                                    val target = if (event.key == Key.DirectionDown) line + 1 else line - 1
                                    if (target in lines.indices) {
                                        val offset = lines.take(target).sumOf { it.length + 1 } + column.coerceAtMost(lines[target].removeSuffix("\r").length)
                                        if (offset !in additionalCursors) additionalCursors += offset
                                    }
                                    true
                                }
                                event.key == Key.Escape -> { additionalCursors.clear(); folded.clear(); false }
                                else -> false
                            }
                        },
                    textStyle = TextStyle(color = colors.foreground, fontFamily = font, fontSize = fontSize.sp, lineHeight = (fontSize * 1.55f).sp, fontFeatureSettings = "\"liga\",\"calt\""),
                    cursorBrush = SolidColor(colors.accent),
                    visualTransformation = transformation,
                    onTextLayout = { layout = it },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                Canvas(Modifier.fillMaxSize()) {
                    additionalCursors.forEach { cursor ->
                        layout?.layoutInput?.let { _ ->
                            val safe = cursor.coerceIn(0, document.text.text.length)
                            val rect = layout?.getCursorRect(safe)
                            if (rect != null) drawRect(colors.accent, topLeft = Offset(rect.left, rect.top), size = Size(2.dp.toPx(), rect.height))
                        }
                    }
                    if (matchingBracket >= 0) {
                        layout?.getCursorRect(matchingBracket.coerceIn(0, document.text.text.length))?.let { rect ->
                            drawRect(colors.accent.copy(alpha = 0.35f), topLeft = Offset(rect.left, rect.top), size = Size(rect.width.coerceAtLeast(4f), rect.height), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                        }
                    }
                }
            }
            AnimatedVisibility(
                model.settings.showMinimap,
                enter = fadeIn(animationSpec = motionSpec()),
                exit = fadeOut(animationSpec = motionSpec()),
            ) { Minimap(document, colors, scroll, fontSize) }
        }
        ExtraKeys(document, model, secondary) { additionalCursors.clear() }
        if (folded.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
                folded.forEach { line -> Text("Unfold ${line + 1}", color = colors.accent, modifier = Modifier.clickable { folded -= line }.padding(6.dp), fontSize = 11.sp) }
            }
        } else if (document.foldableLines.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                document.foldableLines.take(8).forEach { line -> Text("Fold ${line + 1}", color = colors.muted, modifier = Modifier.clickable { folded += line }.padding(6.dp), fontSize = 11.sp) }
            }
        }
    }
    if (showGoTo) {
        var value by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showGoTo = false },
            title = { Text("Go to line") },
            text = { OutlinedTextField(value, { value = it.filter(Char::isDigit) }, label = { Text("Line number") }, singleLine = true) },
            confirmButton = { TextButton(onClick = { value.toIntOrNull()?.let { model.goToLine(document, it) }; showGoTo = false; focus.requestFocus() }) { Text("Go") } },
            dismissButton = { TextButton(onClick = { showGoTo = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FindBar(model: IdeViewModel, document: EditorDocument, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var caseSensitive by remember { mutableStateOf(true) }
    var matches by remember { mutableStateOf<List<IntRange>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val colors = LocalIdeColors.current
    LaunchedEffect(query, regex, caseSensitive, document.revision) {
        matches = if (query.isEmpty()) emptyList() else runCatching { document.search(query, regex, caseSensitive) }.getOrDefault(emptyList())
    }
    Column(Modifier.fillMaxWidth().background(colors.sidebar).padding(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, {
                query = it
                if (it.isEmpty()) matches = emptyList()
            }, Modifier.weight(1f), label = { Text("Find") }, singleLine = true)
            Text("${matches.size}", Modifier.padding(8.dp), color = colors.muted)
            IconButton(onClick = close) { Icon(Icons.Default.Close, "Close find", tint = colors.foreground) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(replacement, { replacement = it }, Modifier.weight(1f), label = { Text("Replace") }, singleLine = true)
            TextButton(onClick = {
                matches.firstOrNull()?.let { match -> scope.launch { document.replaceRange(match.first, match.last + 1, replacement) } }
            }) { Text("Replace") }
            TextButton(onClick = {
                val current = matches
                scope.launch { current.sortedByDescending { it.first }.forEach { match -> document.replaceRange(match.first, match.last + 1, replacement) } }
            }) { Text("All") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(regex, { regex = it }); Text("Regex", color = colors.foreground, fontSize = 12.sp)
            Checkbox(caseSensitive, { caseSensitive = it }); Text("Match case", color = colors.foreground, fontSize = 12.sp)
            if (matches.isNotEmpty()) TextButton(onClick = {
                val next = matches.firstOrNull { it.first >= document.text.selection.end } ?: matches.first()
                document.setSelection(TextRange(next.first, next.last + 1))
            }) { Text("Next") }
        }
    }
}

@Composable
private fun ExtraKeys(document: EditorDocument, model: IdeViewModel, secondary: Boolean, onEscape: () -> Unit) {
    val colors = LocalIdeColors.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var ctrl by remember(document.id) { mutableStateOf(false) }
    fun replaceSelection(insert: String) {
        val selection = document.text.selection
        model.updateWithCursors(
            document,
            TextFieldValue(
                document.text.text.replaceRange(selection.start, selection.end, insert),
                TextRange(selection.start + insert.length),
            ),
            emptyList(),
        ) {}
    }
    Row(Modifier.fillMaxWidth().height(38.dp).background(colors.sidebar).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        listOf("Tab" to "\t", "Esc" to "", "Ctrl" to "", "A" to "A", "C" to "C", "V" to "V", "X" to "X", "Z" to "Z", "Y" to "Y", "←" to "", "↓" to "", "↑" to "", "→" to "", "(" to "(", ")" to ")", "[" to "[", "]" to "]", "{" to "{", "}" to "}", "\"" to "\"", "/" to "/").forEach { (label, insert) ->
            Text(label, color = if (label == "Ctrl" && ctrl) colors.accent else colors.foreground, modifier = Modifier.clickable {
                if (label == "Ctrl") {
                    ctrl = !ctrl
                } else if (ctrl) {
                    val selection = document.text.selection
                    when (label) {
                        "A" -> document.setSelection(TextRange(0, document.text.text.length))
                        "C", "X" -> {
                            if (!selection.collapsed) clipboard.setText(AnnotatedString(document.text.text.substring(selection.start, selection.end)))
                            if (label == "X" && !selection.collapsed) replaceSelection("")
                        }
                        "V" -> clipboard.getText()?.text?.let { replaceSelection(it) }
                        "Z" -> scope.launch { document.undo() }
                        "Y" -> scope.launch { document.redo() }
                        else -> Unit
                    }
                    ctrl = false
                } else {
                    when (label) {
                        "Esc" -> onEscape()
                        "←", "→", "↑", "↓" -> moveCaret(document, label)
                        else -> replaceSelection(insert)
                    }
                }
            }.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 13.sp)
        }
        Text("Ctrl+S", color = colors.accent, modifier = Modifier.clickable { model.save(document); ctrl = false }.padding(12.dp), fontSize = 12.sp)
    }
}

private fun moveCaret(document: EditorDocument, direction: String) {
    val text = document.text.text
    val current = document.text.selection.start
    val target = when (direction) {
        "←" -> (current - 1).coerceAtLeast(0)
        "→" -> (current + 1).coerceAtMost(text.length)
        else -> {
            val lineStart = text.lastIndexOf('\n', (current - 1).coerceAtLeast(0)).takeIf { it >= 0 }?.plus(1) ?: 0
            val column = current - lineStart
            val lines = text.lines()
            val line = text.substring(0, current).count { it == '\n' }
            val targetLine = if (direction == "↑") line - 1 else line + 1
            if (targetLine !in lines.indices) current else lines.take(targetLine).sumOf { it.length + 1 } + column.coerceAtMost(lines[targetLine].removeSuffix("\r").length)
        }
    }
    document.setSelection(TextRange(target))
}

@Composable
private fun Minimap(document: EditorDocument, colors: IdeColors, scroll: androidx.compose.foundation.ScrollState, fontSize: Float) {
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val lineHeight = with(density) { (fontSize * 1.55f).sp.toPx() }
    Canvas(Modifier.width(74.dp).fillMaxHeight().background(colors.sidebar).pointerInput(document.revision, lineHeight) {
        detectTapGestures { offset ->
            val lines = document.text.text.lines()
            val target = ((offset.y / size.height) * lines.size).roundToInt().coerceIn(0, lines.lastIndex)
            scope.launch { scroll.scrollTo((target * lineHeight).roundToInt()) }
        }
    }) {
        val lines = document.text.text.lines()
        val rowHeight = (size.height / lines.size.coerceAtLeast(1)).coerceIn(1f, 4f)
        lines.forEachIndexed { index, line ->
            val length = (line.length.toFloat() / 120f).coerceAtMost(1f)
            drawRect(colors.muted.copy(alpha = 0.45f), topLeft = Offset(4f, index * rowHeight), size = Size(length * (size.width - 8f), rowHeight.coerceAtLeast(1f)))
        }
    }
}

private class FoldHighlightTransformation(
    private val highlights: List<com.sayuki.dangolabs.ide.HighlightSpan>,
    private val foldedLines: List<Int>,
    private val syntax: Map<String, Color>,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val original = text.text
        val lines = original.lines()
        val starts = IntArray(lines.size + 1)
        for (index in lines.indices) starts[index + 1] = starts[index] + lines[index].length + 1
        val ranges = foldedLines.sorted().mapNotNull { line ->
            if (line !in lines.indices) return@mapNotNull null
            val indent = lines[line].takeWhile { it == ' ' || it == '\t' }.length
            val closing = ((line + 1) until lines.size).firstOrNull { candidate -> lines[candidate].isNotBlank() && lines[candidate].takeWhile { it == ' ' || it == '\t' }.length <= indent } ?: lines.lastIndex
            val start = starts[line] + lines[line].length
            val end = starts[closing].coerceAtLeast(start)
            if (end > start) start to end else null
        }.fold(mutableListOf<Pair<Int, Int>>()) { ranges, range ->
            if (ranges.lastOrNull()?.second?.let { range.first >= it } != false) ranges += range
            ranges
        }
        fun mapping(offset: Int): Int {
            var transformed = offset
            for ((start, end) in ranges) {
                if (offset <= start) break
                transformed -= if (offset < end) offset - start - 2 else end - start - 2
            }
            return transformed.coerceIn(0, original.length)
        }
        val builder = buildAnnotatedString {
            var cursor = 0
            ranges.forEach { (start, end) ->
                append(original.substring(cursor, start))
                append(" …")
                cursor = end
            }
            append(original.substring(cursor))
            highlights.forEach { span ->
                val start = mapping(span.start)
                val end = mapping(span.end)
                if (end > start && end <= length) addStyle(SpanStyle(color = syntax[span.kind] ?: Color.Unspecified), start, end)
            }
        }
        val mappingObject = object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = mapping(offset).coerceIn(0, builder.length)
            override fun transformedToOriginal(offset: Int): Int {
                var originalOffset = offset
                var removed = 0
                for ((start, end) in ranges) {
                    val transformedStart = start - removed
                    if (offset <= transformedStart) break
                    if (offset < transformedStart + 2) return start
                    originalOffset += end - start - 2
                    removed += end - start - 2
                }
                return originalOffset.coerceIn(0, original.length)
            }
        }
        return TransformedText(builder, mappingObject)
    }
}
