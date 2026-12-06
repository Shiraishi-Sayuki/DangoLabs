package com.sayuki.dangolabs.ide

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorDocumentTest {
    @Test
    fun removingEitherSideOfCrlfRemovesTheWholeTerminator() {
        val original = "a\r\nb"
        for (range in listOf(1 to 2, 2 to 3, 1 to 3)) {
            val edited = original.replaceRange(range.first, range.second, "")
            val normalized = normalizeCrlfEdit(original, TextFieldValue(edited, TextRange(range.first)))
            assertEquals("ab", normalized.text)
            assertEquals(1, normalized.selection.start)
        }
    }

    @Test
    fun insertionBetweenCrAndLfMovesBeforeTheTerminator() {
        val original = "a\r\nb"
        val edited = original.replaceRange(2, 2, "x")
        val normalized = normalizeCrlfEdit(original, TextFieldValue(edited, TextRange(3)))
        assertEquals("ax\r\nb", normalized.text)
        assertEquals(2, normalized.selection.start)
    }

    @Test
    fun ordinaryUnicodeEditsAreNotChanged() {
        val original = "a😀\r\nb"
        val value = TextFieldValue("a世界\r\nb", TextRange(3))
        assertEquals(value, normalizeCrlfEdit(original, value))
    }
}
