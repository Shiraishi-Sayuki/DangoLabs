package com.sayuki.dangolabs.ide

import androidx.compose.ui.graphics.toArgb
import com.sayuki.dangolabs.ide.ui.parseColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ThemeTest {
    @Test
    fun parsesOpaqueAndTranslucentVsCodeColors() {
        assertEquals(0xFF123456.toInt(), parseColor("#123456").toArgb())
        assertEquals(0x80123456.toInt(), parseColor("#12345680").toArgb())
    }

    @Test
    fun rejectsMalformedColors() {
        assertThrows(IllegalArgumentException::class.java) { parseColor("red") }
        assertThrows(NumberFormatException::class.java) { parseColor("#gggggg") }
    }
}
