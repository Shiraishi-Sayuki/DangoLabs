package com.sayuki.dangolabs.ide

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
        dismissOnboarding()
        rule.onNodeWithContentDescription("Command palette").performClick()
        rule.onNodeWithText("Type a command").performTextInput("terminal")
        rule.onNodeWithText("Terminal: Create New Terminal").performClick()
        rule.waitUntil(timeoutMillis = 10_000) {
            runCatching { rule.onNodeWithContentDescription("New terminal").assertExists() }.isSuccess
        }
        rule.onNodeWithContentDescription("New terminal").assertExists()
    }

    @Test
    fun compactExplorerCreatesAndOpensRealFile() {
        dismissOnboarding()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(context.filesDir, "workspace/ui-flow.rs")
        file.delete()
        rule.onNodeWithText("EXPLORER").assertExists()
        rule.onNodeWithContentDescription("New file").performClick()
        rule.onNodeWithText("Name").performTextInput(file.name)
        rule.onNodeWithText("Create").performClick()
        rule.waitUntil(timeoutMillis = 10_000) {
            runCatching { rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun dismissOnboarding() {
        rule.waitForIdle()
        if (rule.onAllNodesWithText("Use the private workspace").fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText("Use the private workspace").performClick()
        }
    }
}
