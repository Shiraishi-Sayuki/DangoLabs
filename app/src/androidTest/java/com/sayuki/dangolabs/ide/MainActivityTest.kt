package com.sayuki.dangolabs.ide

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test

class MainActivityTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun commandPaletteCreatesRealTerminalTab() {
        rule.onNodeWithText("Use the private workspace").performClick()
        rule.onNodeWithContentDescription("Command palette").performClick()
        rule.onNodeWithText("Type a command").performTextInput("terminal")
        rule.onNodeWithText("Terminal: Create New Terminal").performClick()
        rule.waitUntil(timeoutMillis = 10_000) {
            runCatching { rule.onNodeWithContentDescription("New terminal").assertExists() }.isSuccess
        }
        rule.onNodeWithContentDescription("New terminal").assertExists()
    }
}
