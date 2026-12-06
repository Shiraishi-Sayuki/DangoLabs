package com.sayuki.dangolabs.ide

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val jobs = ConcurrentHashMap<String, Job>()
    @Volatile private var closed = false
    val sessions = mutableStateListOf<TerminalSession>()
    var activeId = mutableStateOf<String?>(null)
    var error = mutableStateOf<String?>(null)
    var splitId = mutableStateOf<String?>(null)

    fun create(columns: Int = 100, rows: Int = 30, restored: String = "", split: Boolean = false) {
        if (closed) return
        val session = TerminalSession()
        val job = scope.launch {
            runCatching {
                Sandbox.prepare(application)
                val saved = restored.takeIf { it.isNotEmpty() }?.let { json.decodeFromString<TerminalSessionState>(it) }
                val configuration = json.encodeToString(TerminalConfiguration.serializer(), saved?.config ?: Sandbox.terminalConfiguration(application, columns, rows))
                session.handle = TerminalBridge.terminalOpen(configuration, saved?.transcript.orEmpty())
                withContext(Dispatchers.Main) {
                    sessions += session
                    if (split) splitId.value = session.id else activeId.value = session.id
                }
                var renderedRevision = -1L
                var renderedScroll = -1
                var statusTick = 0
                while (session.handle != 0L) {
                    val handle = session.handle
                    val requestedScroll = session.scrollOffset.value
                    val revision = TerminalBridge.terminalRevision(handle)
                    if (session.snapshot.value == null || revision != renderedRevision || requestedScroll != renderedScroll) {
                        val snapshot = json.decodeFromString<TerminalSnapshot>(TerminalBridge.terminalSnapshot(handle, requestedScroll))
                        session.snapshot.value = snapshot
                        session.scrollOffset.value = snapshot.scroll_offset
                        session.title.value = snapshot.title.ifEmpty { "Terminal" }
                        renderedRevision = revision
                        renderedScroll = snapshot.scroll_offset
                    }
                    if (statusTick++ % 4 == 0) {
                        val exit = TerminalBridge.terminalExitStatus(handle)
                        if (exit.isNotEmpty()) session.exited.value = json.decodeFromString(exit)
                    }
                    kotlinx.coroutines.delay(50)
                }
            }.onFailure {
                val failedHandle = session.handle
                session.handle = 0L
                if (failedHandle != 0L) runCatching { TerminalBridge.terminalClose(failedHandle) }
                withContext(Dispatchers.Main) {
                    sessions.remove(session)
                    if (it !is kotlinx.coroutines.CancellationException) error.value = it.message ?: "Terminal failed"
                }
            }
        }
        jobs[session.id] = job
        job.invokeOnCompletion { jobs.remove(session.id) }
    }

    fun write(session: TerminalSession, text: String) {
        if (closed || session.handle == 0L) return
        scope.launch { runCatching { TerminalBridge.terminalWrite(session.handle, text.toByteArray(Charsets.UTF_8)) } }
    }

    fun resize(session: TerminalSession, columns: Int, rows: Int) {
        if (closed || session.handle == 0L || columns <= 0 || rows <= 0 || (session.lastColumns == columns && session.lastRows == rows)) return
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
        val job = jobs.remove(session.id)
        if (handle != 0L) scope.launch {
            job?.join()
            runCatching { TerminalBridge.terminalClose(handle) }
        }
    }

    fun restore(state: String, split: Boolean = false) = create(restored = state, split = split)

    fun split() {
        if (splitId.value == null) create(split = true) else splitId.value = null
    }

    fun exportStates(): List<String> = sessions.mapNotNull { session ->
        if (session.handle == 0L) null else runCatching { TerminalBridge.terminalExportState(session.handle) }.getOrNull()
    }

    fun close() {
        if (closed) return
        closed = true
        val handles = sessions.map { it.handle }.filter { it != 0L }
        val pending = jobs.values.toList()
        sessions.forEach { it.handle = 0 }
        sessions.clear()
        splitId.value = null
        scope.launch {
            pending.forEach { it.join() }
            handles.forEach { handle -> runCatching { TerminalBridge.terminalClose(handle) } }
            scope.cancel()
        }
    }
}

class PackageController(private val application: Application) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val openMutex = Mutex()
    private val operationMutex = Mutex()
    @Volatile private var closed = false
    private var handle = 0L
    var available = mutableStateOf<List<PackageInfo>>(emptyList())
    var installed = mutableStateOf<List<InstalledPackage>>(emptyList())
    var busy = mutableStateOf(false)
    var progress = mutableStateOf<PackageProgress?>(null)
    var message = mutableStateOf<String?>(null)

    private suspend fun ensureOpen(): Long = openMutex.withLock {
        withContext(Dispatchers.IO) {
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
    }

    fun refresh(query: String = "") {
        if (busy.value || closed) return
        busy.value = true
        scope.launch {
            operationMutex.withLock {
                runCatching {
                    val native = ensureOpen()
                    val found = json.decodeFromString<List<PackageInfo>>(PackageBridge.packageSearch(native, query))
                    val current = json.decodeFromString<List<InstalledPackage>>(PackageBridge.packageList(native))
                    found to current
                }.onSuccess { (found, current) -> withContext(Dispatchers.Main) { available.value = found; installed.value = current; busy.value = false } }
                    .onFailure { withContext(Dispatchers.Main) { message.value = it.message; busy.value = false } }
            }
        }
    }

    fun install(name: String) = operation { native -> PackageBridge.packageInstall(native, name, null) }
    fun upgrade() = operation { native -> PackageBridge.packageUpgrade(native) }
    fun remove(name: String) = operation { native -> PackageBridge.packageRemove(native, name); "[]" }

    private fun operation(block: (Long) -> String) {
        if (busy.value || closed) return
        busy.value = true
        progress.value = null
        scope.launch {
            operationMutex.withLock {
                val native = runCatching { ensureOpen() }.getOrElse { failure ->
                    withContext(Dispatchers.Main) { message.value = failure.message; busy.value = false }
                    return@withLock
                }
                val reporter = scope.launch {
                while (true) {
                    val raw = PackageBridge.packageProgress(native)
                    if (raw.isNotEmpty()) progress.value = json.decodeFromString(raw)
                    kotlinx.coroutines.delay(100)
                }
            }
            try {
                runCatching {
                    val result = block(native)
                    val current = json.decodeFromString<List<InstalledPackage>>(PackageBridge.packageList(native))
                    result to current
                }.onSuccess { (_, current) -> withContext(Dispatchers.Main) { installed.value = current; busy.value = false; message.value = null; refresh() } }
                    .onFailure { withContext(Dispatchers.Main) { message.value = it.message; busy.value = false } }
                } finally {
                    reporter.cancel()
                    reporter.join()
                }
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        scope.launch {
            operationMutex.withLock {
                openMutex.withLock {
                    if (handle != 0L) runCatching { PackageBridge.packageClose(handle) }
                    handle = 0L
                }
            }
            scope.cancel()
        }
    }
}
