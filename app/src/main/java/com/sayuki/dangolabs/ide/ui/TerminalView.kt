package com.sayuki.dangolabs.ide.ui

import android.content.ClipData
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.sayuki.dangolabs.ide.TerminalCell
import com.sayuki.dangolabs.ide.TerminalColor
import com.sayuki.dangolabs.ide.TerminalController
import com.sayuki.dangolabs.ide.TerminalSession
import com.sayuki.dangolabs.ide.TerminalSnapshot
import kotlinx.coroutines.launch

private class TerminalInputView(context: Context, private val input: (String) -> Unit) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                input(text?.toString().orEmpty())
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceAtLeast(1)) { input("\u007f") }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                return this@TerminalInputView.handleKeyEvent(event) || super.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = handleKeyEvent(event) || super.onKeyDown(keyCode, event)

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val sequence = when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A"
            KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C"
            KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D"
            KeyEvent.KEYCODE_MOVE_HOME -> "\u001b[H"
            KeyEvent.KEYCODE_MOVE_END -> "\u001b[F"
            KeyEvent.KEYCODE_PAGE_UP -> "\u001b[5~"
            KeyEvent.KEYCODE_PAGE_DOWN -> "\u001b[6~"
            else -> {
                val character = event.getUnicodeChar(event.metaState)
                if (event.isCtrlPressed && event.keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) {
                    ((event.keyCode - KeyEvent.KEYCODE_A + 1).toChar()).toString()
                } else if (character != 0) character.toChar().toString() else return false
            }
        }
        input(sequence)
        return true
    }
}

@Composable
fun TerminalPanel(controller: TerminalController) {
    val colors = LocalIdeColors.current
    Column(Modifier.fillMaxSize().background(colors.panel)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            controller.sessions.forEach { session ->
                Row(
                    Modifier.clickable { controller.activeId.value = session.id }.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(session.title.value, color = if (controller.activeId.value == session.id) colors.accent else colors.muted, fontSize = 12.sp)
                    IconButton(onClick = { controller.close(session) }, Modifier.size(24.dp)) { Text("×", color = colors.muted) }
                }
            }
            IconButton(onClick = { controller.create() }, Modifier.size(28.dp)) { Icon(Icons.Default.Add, "New terminal", tint = colors.foreground) }
            IconButton(onClick = controller::split, Modifier.size(28.dp)) { Icon(Icons.Default.CallSplit, "Split terminal", tint = colors.foreground) }
        }
        val active = controller.sessions.firstOrNull { it.id == controller.activeId.value } ?: controller.sessions.firstOrNull()
        if (active == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No terminal is open", color = colors.muted)
                    Text("Open a real Android PTY shell", color = colors.muted, fontSize = 12.sp)
                    IconButton(onClick = { controller.create() }) { Icon(Icons.Default.Add, "Open terminal", tint = colors.accent) }
                }
            }
            return@Column
        }
        TerminalExtraKeys(active, controller)
        val split = controller.sessions.firstOrNull { it.id == controller.splitId.value }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { TerminalSurface(active, controller) }
            if (split != null) Box(Modifier.weight(1f)) { TerminalSurface(split, controller) }
        }
    }
}

@Composable
private fun TerminalExtraKeys(session: TerminalSession, controller: TerminalController) {
    val colors = LocalIdeColors.current
    var ctrl by remember(session.id) { mutableStateOf(false) }
    val keys = listOf("Tab", "Esc", "Ctrl", "C", "V", "X", "Z", "A", "←", "↓", "↑", "→", "(", ")", "[", "]", "{", "}", "-", "/", "|")
    Row(Modifier.fillMaxWidth().background(colors.sidebar).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        keys.forEach { label ->
            Text(
                label,
                color = if (label == "Ctrl" && ctrl) colors.accent else colors.foreground,
                fontSize = 12.sp,
                modifier = Modifier.clickable {
                    when (label) {
                        "Ctrl" -> ctrl = !ctrl
                        "Tab" -> controller.write(session, "\t")
                        "Esc" -> { controller.write(session, "\u001b"); ctrl = false }
                        "←" -> controller.write(session, "\u001b[D")
                        "↓" -> controller.write(session, "\u001b[B")
                        "↑" -> controller.write(session, "\u001b[A")
                        "→" -> controller.write(session, "\u001b[C")
                        else -> {
                            if (ctrl && label.length == 1 && label[0] in 'A'..'Z') {
                                controller.write(session, (label[0].code - 'A'.code + 1).toChar().toString())
                                ctrl = false
                            } else controller.write(session, label)
                        }
                    }
                }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun TerminalSurface(session: TerminalSession, controller: TerminalController) {
    val colors = LocalIdeColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val paint = remember {
        Paint().apply {
            typeface = Typeface.MONOSPACE
            textSize = 13.sp.value * context.resources.displayMetrics.density
            isAntiAlias = true
        }
    }
    val cellWidth = remember { paint.measureText("M") }
    val cellHeight = paint.fontMetrics.let { it.descent - it.ascent }
    val reduceMotion = LocalReduceMotion.current
    val bell = remember(session.id) { Animatable(0f) }
    val bellCount = session.snapshot.value?.bell_count
    LaunchedEffect(bellCount, reduceMotion) {
        if (bellCount != null && bellCount > 0 && !reduceMotion) {
            bell.snapTo(0.8f)
            bell.animateTo(0f, tween(350))
        }
    }
    val cursorAlpha = if (reduceMotion) 0.75f else {
        val transition = rememberInfiniteTransition(label = "terminal-cursor")
        val alpha by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(530), RepeatMode.Reverse),
            label = "terminal-cursor-alpha",
        )
        alpha
    }
    val inputView = remember(session.id) {
        TerminalInputView(context) { controller.write(session, it) }.apply {
            setOnClickListener {
                requestFocus()
                context.getSystemService(InputMethodManager::class.java).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
    Box(Modifier.fillMaxSize().border(2.dp, colors.accent.copy(alpha = bell.value))) {
        Canvas(
            Modifier.fillMaxSize().onSizeChanged { dimensions ->
                controller.resize(session, (dimensions.width / cellWidth).toInt().coerceAtLeast(2), (dimensions.height / cellHeight).toInt().coerceAtLeast(2))
            }.clickable {
                inputView.requestFocus()
                context.getSystemService(InputMethodManager::class.java).showSoftInput(inputView, InputMethodManager.SHOW_IMPLICIT)
            },
        ) {
            val snapshot = session.snapshot.value
            if (snapshot != null) {
                for ((index, cell) in snapshot.cells.withIndex()) {
                    val row = index / snapshot.cols
                    val col = index % snapshot.cols
                    val x = col * cellWidth
                    val y = row * cellHeight
                    val background = terminalColor(cell.bg, colors.background, isBackground = true)
                    val foreground = terminalColor(cell.fg, colors.foreground, isBackground = false)
                    drawRect(if (cell.inverse) foreground else background, topLeft = androidx.compose.ui.geometry.Offset(x, y), size = androidx.compose.ui.geometry.Size(cellWidth * if (cell.wide) 2 else 1, cellHeight))
                    if (cell.text.isNotEmpty() && !cell.wide_continuation) {
                        paint.color = (if (cell.inverse) background else foreground).toArgb()
                        paint.isFakeBoldText = cell.bold
                        paint.isUnderlineText = cell.underline
                        paint.textSkewX = if (cell.italic) -0.25f else 0f
                        drawContext.canvas.nativeCanvas.drawText(cell.text, x, y - paint.fontMetrics.ascent, paint)
                    }
                }
                if (snapshot.cursor_visible) {
                    val x = snapshot.cursor_col * cellWidth
                    val y = snapshot.cursor_row * cellHeight
                    drawRect(colors.accent.copy(alpha = cursorAlpha), topLeft = androidx.compose.ui.geometry.Offset(x, y), size = androidx.compose.ui.geometry.Size(cellWidth, cellHeight))
                }
            }
        }
        AndroidView(factory = { inputView }, modifier = Modifier.size(1.dp).align(Alignment.BottomStart))
        Column(Modifier.align(Alignment.TopEnd).background(colors.panel.copy(alpha = 0.85f))) {
            IconButton(onClick = { scope.launch { session.scrollOffset.value += 5 } }) { Icon(Icons.Default.KeyboardArrowUp, "Scroll back", tint = colors.foreground) }
            IconButton(onClick = { scope.launch { session.scrollOffset.value = (session.scrollOffset.value - 5).coerceAtLeast(0) } }) { Icon(Icons.Default.KeyboardArrowDown, "Scroll forward", tint = colors.foreground) }
            IconButton(onClick = {
                val text = plainTerminalText(session.snapshot.value)
                clipboard.setText(AnnotatedString(text))
            }) { Icon(Icons.Default.ContentCopy, "Copy visible terminal", tint = colors.foreground) }
            IconButton(onClick = { clipboard.getText()?.text?.let { controller.write(session, it) } }) { Icon(Icons.Default.ContentPaste, "Paste", tint = colors.foreground) }
        }
        session.exited.value?.let { exit ->
            val status = exit.signal?.let { "signal $it" } ?: "code ${exit.code}"
            Text("Process exited ($status) · tap + for a new shell", color = colors.warning, modifier = Modifier.align(Alignment.BottomCenter).background(colors.panel).padding(8.dp))
        }
    }
}

private fun plainTerminalText(snapshot: TerminalSnapshot?): String {
    snapshot ?: return ""
    return snapshot.cells.chunked(snapshot.cols).joinToString("\n") { row -> row.joinToString("") { it.text }.trimEnd() }
}

private fun terminalColor(color: TerminalColor, default: Color, isBackground: Boolean): Color = when (color.type) {
    "indexed" -> {
        val index = color.value?.toString()?.toIntOrNull() ?: 0
        Color(xtermRgb(index))
    }
    "rgb" -> {
        val values = color.value.toString().trim('[', ']').split(',').mapNotNull { it.trim().toIntOrNull() }
        if (values.size == 3) Color(values[0], values[1], values[2]) else default
    }
    else -> default
}

private fun xtermRgb(index: Int): Int {
    val base = intArrayOf(0x000000, 0xCD3131, 0x0DBC79, 0xE5E510, 0x2472C8, 0xBC3FBC, 0x11A8CD, 0xE5E5E5, 0x666666, 0xF14C4C, 0x23D18B, 0xF5F543, 0x3B8EEA, 0xD670D6, 0x29B8DB, 0xFFFFFF)
    return when (index) {
        in base.indices -> base[index]
        in 16..231 -> {
            val value = index - 16
            val red = value / 36
            val green = (value / 6) % 6
            val blue = value % 6
            fun channel(v: Int) = if (v == 0) 0 else 55 + v * 40
            (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
        }
        in 232..255 -> { val value = 8 + (index - 232) * 10; (value shl 16) or (value shl 8) or value }
        else -> 0
    }
}
