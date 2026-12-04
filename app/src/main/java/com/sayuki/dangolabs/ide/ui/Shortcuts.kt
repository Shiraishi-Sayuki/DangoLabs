package com.sayuki.dangolabs.ide.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key

fun matchesShortcut(event: KeyEvent, specification: String): Boolean {
    val parts = specification.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return false
    val ctrl = parts.any { it == "ctrl" || it == "control" }
    val shift = "shift" in parts
    val alt = "alt" in parts
    if (event.isCtrlPressed != ctrl || event.isShiftPressed != shift || event.isAltPressed != alt) return false
    val key = when (parts.last()) {
        "a" -> Key.A; "b" -> Key.B; "c" -> Key.C; "d" -> Key.D; "e" -> Key.E
        "f" -> Key.F; "g" -> Key.G; "h" -> Key.H; "i" -> Key.I; "j" -> Key.J
        "k" -> Key.K; "l" -> Key.L; "m" -> Key.M; "n" -> Key.N; "o" -> Key.O
        "p" -> Key.P; "q" -> Key.Q; "r" -> Key.R; "s" -> Key.S; "t" -> Key.T
        "u" -> Key.U; "v" -> Key.V; "w" -> Key.W; "x" -> Key.X; "y" -> Key.Y; "z" -> Key.Z
        "up" -> Key.DirectionUp; "down" -> Key.DirectionDown; "left" -> Key.DirectionLeft; "right" -> Key.DirectionRight
        "enter" -> Key.Enter; "tab" -> Key.Tab; "escape", "esc" -> Key.Escape
        "home" -> Key.MoveHome; "end" -> Key.MoveEnd; "pageup" -> Key.PageUp; "pagedown" -> Key.PageDown
        else -> return false
    }
    return event.key == key
}
