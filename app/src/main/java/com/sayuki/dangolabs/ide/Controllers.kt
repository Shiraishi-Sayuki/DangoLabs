package com.sayuki.dangolabs.ide

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class TerminalSession(val id: String = UUID.randomUUID().toString()) {
    var handle: Long = 0
    var snapshot = mutableStateOf<TerminalSnapshot?>(null)
    var exited = mutableStateOf<TerminalExit?>(null)
    var scrollOffset = mutableStateOf(0)
    var title = mutableStateOf("Terminal")
    var lastColumns = 0
    var lastRows = 0
}

class TerminalController(private val application: Application) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val sessions = mutableStateListOf<TerminalSession>()
    var activeId = mutableStateOf<String?>(null)
    var error = mutableStateOf<String?>(null)
    var splitId = mutableStateOf<String?>(null)

    fun create(columns: Int = 100, rows: Int = 30, restored: String = "", split: Boolean = false) {
        scope.launch {
            runCatching {
                Sandbox.prepare(application)
                val session = TerminalSession()
                val saved = restored.takeIf { it.isNotEmpty() }?.let { json.decodeFromString<TerminalSessionState>(it) }
                val configuration = json.encodeToString(TerminalConfiguration.serializer(), saved?.config ?: Sandbox.terminalConfiguration(application, columns, rows))
                session.handle = TerminalBridge.terminalOpen(configuration, saved?.transcript.orEmpty())
                val state = TerminalBridge.terminalSnapshot(session.handle, 0)
                session.snapshot.value = json.decodeFromString(state)
                withContext(Dispatchers.Main) {
                    sessions += session
                    if (split) splitId.value = session.id else activeId.value = session.id
                }
                while (session.handle != 0L) {
                    val handle = session.handle
                    session.snapshot.value = json.decodeFromString(TerminalBridge.terminalSnapshot(handle, session.scrollOffset.value))
                    val exit = TerminalBridge.terminalExitStatus(handle)
                    if (exit.isNotEmpty()) session.exited.value = json.decodeFromString(exit)
                    session.title.value = session.snapshot.value?.title?.ifEmpty { "Terminal" } ?: "Terminal"
                    kotlinx.coroutines.delay(50)
                }
            }.onFailure {
                withContext(Dispatchers.Main) { error.value = it.message ?: "Terminal failed" }
            }
        }
    }

    fun write(session: TerminalSession, text: String) {
        if (session.handle == 0L) return
        scope.launch { runCatching { TerminalBridge.terminalWrite(session.handle, text.toByteArray(Charsets.UTF_8)) } }
    }

    fun resize(session: TerminalSession, columns: Int, rows: Int) {
        if (session.handle == 0L || columns <= 0 || rows <= 0 || (session.lastColumns == columns && session.lastRows == rows)) return
        session.lastColumns = columns
        session.lastRows = rows
        scope.launch { runCatching { TerminalBridge.terminalResize(session.handle, columns, rows) }.onFailure { error.value = it.message } }
    }

    fun close(session: TerminalSession) {
        val handle = session.handle
        session.handle = 0
        sessions.remove(session)
        if (splitId.value == session.id) splitId.value = null
        activeId.value = sessions.firstOrNull()?.id
        if (handle != 0L) scope.launch { runCatching { TerminalBridge.terminalClose(handle) } }
    }

    fun restore(state: String, split: Boolean = false) = create(restored = state, split = split)

    fun split() {
        if (splitId.value == null) create(split = true) else splitId.value = null
    }

    fun exportStates(): List<String> = sessions.mapNotNull { session ->
        if (session.handle == 0L) null else runCatching { TerminalBridge.terminalExportState(session.handle) }.getOrNull()
    }

    fun close() {
        val handles = sessions.map { it.handle }.filter { it != 0L }
        sessions.forEach { it.handle = 0 }
        sessions.clear()
        splitId.value = null
        scope.cancel()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            handles.forEach { handle -> runCatching { TerminalBridge.terminalClose(handle) } }
        }
    }
}

class PackageController(private val application: Application) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var handle = 0L
    var available = mutableStateOf<List<PackageInfo>>(emptyList())
    var installed = mutableStateOf<List<InstalledPackage>>(emptyList())
    var busy = mutableStateOf(false)
    var message = mutableStateOf<String?>(null)

    private suspend fun ensureOpen(): Long = withContext(Dispatchers.IO) {
        Sandbox.prepare(application)
        if (handle == 0L) {
            val file = Sandbox.repositories(application)
            val repositories = if (file.exists()) file.readText() else "[]"
            handle = PackageBridge.packageOpen(
                Sandbox.prefix(application).absolutePath,
                File(application.cacheDir, "packages").absolutePath,
                repositories,
            )
        }
        handle
    }

    fun refresh(query: String = "") {
        if (busy.value) return
        busy.value = true
        scope.launch {
            runCatching {
                val native = ensureOpen()
                val found = json.decodeFromString<List<PackageInfo>>(PackageBridge.packageSearch(native, query))
                val current = json.decodeFromString<List<InstalledPackage>>(PackageBridge.packageList(native))
                found to current
            }.onSuccess { (found, current) -> withContext(Dispatchers.Main) { available.value = found; installed.value = current; busy.value = false } }
                .onFailure { withContext(Dispatchers.Main) { message.value = it.message; busy.value = false } }
        }
    }

    fun install(name: String) = operation { native -> PackageBridge.packageInstall(native, name, null) }
    fun upgrade() = operation { native -> PackageBridge.packageUpgrade(native) }
    fun remove(name: String) = operation { native -> PackageBridge.packageRemove(native, name); "[]" }

    private fun operation(block: (Long) -> String) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            runCatching {
                val result = block(ensureOpen())
                val current = json.decodeFromString<List<InstalledPackage>>(PackageBridge.packageList(ensureOpen()))
                result to current
            }.onSuccess { (_, current) -> withContext(Dispatchers.Main) { installed.value = current; busy.value = false; message.value = null; refresh() } }
                .onFailure { withContext(Dispatchers.Main) { message.value = it.message; busy.value = false } }
        }
    }

    fun close() {
        if (handle != 0L) runCatching { PackageBridge.packageClose(handle) }
        handle = 0L
        scope.cancel()
    }
}
