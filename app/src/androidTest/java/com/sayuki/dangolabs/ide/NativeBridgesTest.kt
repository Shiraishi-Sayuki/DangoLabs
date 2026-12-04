package com.sayuki.dangolabs.ide

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NativeBridgesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun packagedDangoExecutableRunsOnBionic() = runBlocking {
        Sandbox.prepare(context)
        val executable = File(context.applicationInfo.nativeLibraryDir, "libdango_cli.so")
        assertTrue("Packaged dango executable is missing", executable.exists())
        val process = ProcessBuilder(executable.absolutePath, "--version").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, process.waitFor())
        assertTrue(output.contains("dango"))
    }

    @Test
    fun editorEditsSearchesUndoesAndSavesThroughJni() = runBlocking {
        val file = File(context.cacheDir, "native-editor-test.rs")
        file.writeText("fn main() {\n    println!(\"😀\");\n}\n")
        val document = EditorDocument(path = file.absolutePath, initialText = file.readText())
        try {
            document.open()
            document.replaceRange(0, 0, "// Native edit\n")
            val matches = document.search("println!", false, true)
            assertEquals(1, matches.size)
            val open = document.text.text.indexOf('{')
            val close = document.text.text.indexOf('}', open + 1)
            assertEquals(close, document.matchingBracket(open))
            document.save()
            assertTrue(file.readText().startsWith("// Native edit\n"))
            document.undo()
            assertTrue(!document.text.text.startsWith("// Native edit\n"))
            document.redo()
            assertTrue(document.text.text.startsWith("// Native edit\n"))
        } finally {
            document.close()
            file.delete()
        }
    }

    @Test
    fun androidPtyParsesRealShellOutput() = runBlocking {
        Sandbox.prepare(context)
        val configuration = Sandbox.terminalConfiguration(context).copy(
            args = listOf("-c", "printf '\\033[1;38;2;10;20;30mDango😀\\033[0m\\n'; exit 0"),
        )
        val handle = TerminalBridge.terminalOpen(Json.encodeToString(TerminalConfiguration.serializer(), configuration), "")
        try {
            var text = ""
            withTimeout(10_000) {
                while (true) {
                    val snapshot = Json.decodeFromString<TerminalSnapshot>(TerminalBridge.terminalSnapshot(handle, 0))
                    text = snapshot.cells.joinToString("") { it.text }
                    if (text.contains("Dango😀") && TerminalBridge.terminalExitStatus(handle).isNotEmpty()) break
                    delay(20)
                }
            }
            assertTrue(text.contains("Dango😀"))
        } finally {
            TerminalBridge.terminalClose(handle)
        }
    }
}
