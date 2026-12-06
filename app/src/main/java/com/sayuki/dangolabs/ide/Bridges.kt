package com.sayuki.dangolabs.ide

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

object TerminalBridge {
    init { System.loadLibrary("dango_jni") }
    @JvmStatic external fun terminalOpen(configurationJson: String, transcript: String): Long
    @JvmStatic external fun terminalWrite(handle: Long, bytes: ByteArray)
    @JvmStatic external fun terminalResize(handle: Long, columns: Int, rows: Int)
    @JvmStatic external fun terminalSnapshot(handle: Long, scrollOffset: Int): String
    @JvmStatic external fun terminalRevision(handle: Long): Long
    @JvmStatic external fun terminalExitStatus(handle: Long): String
    @JvmStatic external fun terminalExportState(handle: Long): String
    @JvmStatic external fun terminalClose(handle: Long)
}

object PackageBridge {
    init { System.loadLibrary("dango_jni") }
    @JvmStatic external fun packageOpen(prefix: String, cache: String, repositoriesJson: String): Long
    @JvmStatic external fun packageSearch(handle: Long, query: String): String
    @JvmStatic external fun packageInfo(handle: Long, name: String): String
    @JvmStatic external fun packageList(handle: Long): String
    @JvmStatic external fun packageInstall(handle: Long, name: String, constraint: String?): String
    @JvmStatic external fun packageRemove(handle: Long, name: String)
    @JvmStatic external fun packageUpgrade(handle: Long): String
    @JvmStatic external fun packageProgress(handle: Long): String
    @JvmStatic external fun packageClose(handle: Long)
}

@Serializable
data class TerminalConfiguration(
    val executable: String,
    val args: List<String>,
    val cwd: String,
    val env: List<List<String>>,
    val cols: Int,
    val rows: Int,
)

@Serializable
data class TerminalColor(val type: String, val value: JsonElement? = null)
@Serializable
data class TerminalCell(
    val text: String,
    val fg: TerminalColor,
    val bg: TerminalColor,
    val bold: Boolean,
    val italic: Boolean,
    val underline: Boolean,
    val inverse: Boolean,
    val wide: Boolean,
    val wide_continuation: Boolean,
)
@Serializable
data class TerminalSnapshot(
    val revision: Long,
    val cols: Int,
    val rows: Int,
    val cells: List<TerminalCell>,
    val cursor_row: Int,
    val cursor_col: Int,
    val cursor_visible: Boolean,
    val scroll_offset: Int,
    val title: String,
    val bell_count: Int,
)
@Serializable
data class TerminalExit(val code: Int, val success: Boolean, val signal: String? = null)
@Serializable
data class TerminalSessionState(val config: TerminalConfiguration, val title: String, val transcript: String)

@Serializable
data class Repository(val name: String, val url: String, val public_key: String)
@Serializable
data class PackageInfo(
    val name: String,
    val version: String,
    val description: String,
    val dependencies: Map<String, String> = emptyMap(),
    val url: String,
    val sha256: String,
    val size: Long,
    val repository: String,
)
@Serializable
data class PackageProgress(
    val type: String,
    val repository: String? = null,
    @SerialName("package") val packageName: String? = null,
    val downloaded: Long? = null,
    val total: Long? = null,
)

@Serializable
data class InstalledPackage(
    val name: String,
    val version: String,
    val repository: String,
    val dependencies: Map<String, String> = emptyMap(),
    val files: List<String>,
)
@Serializable
data class HighlightSpan(val start: Int, val end: Int, val kind: String)
