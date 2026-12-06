package com.sayuki.dangolabs.ide

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class LspClient(
    private val application: Application,
    private val root: File,
    private val language: String,
    private val onDiagnostics: (List<Problem>) -> Unit,
    private val onLog: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement?>>()
    private val ids = AtomicInteger(1)
    private val writeLock = Mutex()
    private var process: Process? = null
    private val documentVersions = ConcurrentHashMap<String, Int>()

    suspend fun start() {
        val command = commandFor(language) ?: throw IllegalStateException("No language server is configured for $language")
        val executable = findExecutable(command.first()) ?: throw IllegalStateException("${command.first()} is not installed; install the corresponding SDK package")
        val started = ProcessBuilder(listOf(executable) + command.drop(1))
            .directory(root)
            .apply {
                environment().putAll(Sandbox.terminalConfiguration(application).env.associate { it[0] to it[1] })
                environment()["HOME"] = Sandbox.home(application).absolutePath
                environment()["TERM"] = "dumb"
            }
            .start()
        process = started
        scope.launch { readLoop(started.inputStream) }
        scope.launch {
            started.errorStream.bufferedReader().useLines { lines -> lines.forEach { onLog("${command.first()}: $it") } }
        }
        request("initialize", buildJsonObject {
            put("processId", null)
            put("rootUri", root.toURI().toString())
            put("capabilities", buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("publishDiagnostics", buildJsonObject { put("relatedInformation", true) })
                    put("definition", buildJsonObject { put("dynamicRegistration", false) })
                    put("hover", buildJsonObject { put("contentFormat", buildJsonArray { addString("markdown"); addString("plaintext") }) })
                })
                put("workspace", buildJsonObject { put("configuration", true) })
            })
            put("clientInfo", buildJsonObject { put("name", "DangoLabs"); put("version", "0.1.0") })
        })
        notify("initialized", buildJsonObject {})
    }

    suspend fun didOpen(document: EditorDocument) {
        check(process != null) { "Language server is not running" }
        if (languageFor(document.path) != language) return
        val version = 1
        documentVersions[document.path] = version
        notify("textDocument/didOpen", buildJsonObject {
            put("textDocument", buildJsonObject {
                put("uri", File(document.path).toURI().toString())
                put("languageId", language)
                put("version", version)
                put("text", document.text.text)
            })
        })
    }

    suspend fun didChange(document: EditorDocument) {
        if (process == null || languageFor(document.path) != language) return
        val previous = documentVersions[document.path]
        if (previous == null) {
            didOpen(document)
            return
        }
        val version = previous + 1
        documentVersions[document.path] = version
        notify("textDocument/didChange", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", File(document.path).toURI().toString()); put("version", version) })
            put("contentChanges", buildJsonArray { add(buildJsonObject { put("text", document.text.text) }) })
        })
    }

    suspend fun definition(document: EditorDocument): JsonElement? {
        val selection = document.text.selection.start
        val before = document.text.text.substring(0, selection.coerceIn(0, document.text.text.length))
        val line = before.count { it == '\n' }
        val character = before.length - before.lastIndexOf('\n') - 1
        return request("textDocument/definition", buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", File(document.path).toURI().toString()) })
            put("position", buildJsonObject { put("line", line); put("character", character.coerceAtLeast(0)) })
        })
    }

    private suspend fun request(method: String, params: JsonObject): JsonElement? {
        val id = ids.getAndIncrement()
        val result = CompletableDeferred<JsonElement?>()
        pending[id] = result
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        })
        return try {
            withTimeout(15_000) { result.await() }
        } finally {
            pending.remove(id)
        }
    }

    private suspend fun notify(method: String, params: JsonObject) {
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        })
    }

    private suspend fun send(message: JsonObject) {
        val bytes = json.encodeToString(JsonObject.serializer(), message).toByteArray(Charsets.UTF_8)
        writeLock.withLock {
            val stream = process?.outputStream ?: throw IllegalStateException("Language server is closed")
            stream.write("Content-Length: ${bytes.size}\r\n\r\n".toByteArray(Charsets.US_ASCII))
            stream.write(bytes)
            stream.flush()
        }
    }

    private fun readLoop(input: InputStream) {
        try {
            while (scope.isActive) {
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readHeaderLine(input) ?: return
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull() ?: continue
                if (length > 16 * 1024 * 1024) throw IllegalStateException("Language server message exceeds 16 MiB")
                val bytes = readBytes(input, length) ?: return
                val message = json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
                val id = message["id"]?.jsonPrimitive?.intOrNull
                val method = message["method"]?.jsonPrimitive?.contentOrNull
                if (id != null && method == null) {
                    if (message["error"] != null) pending.remove(id)?.completeExceptionally(IllegalStateException(message["error"].toString()))
                    else pending.remove(id)?.complete(message["result"])
                } else if (method == "textDocument/publishDiagnostics") {
                    val params = message["params"]?.jsonObject ?: continue
                    val uri = params["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val file = runCatching { File(URI(uri)).path }.getOrDefault(uri)
                    val diagnostics = params["diagnostics"]?.jsonArray.orEmpty().mapNotNull { item ->
                        val diagnostic = item.jsonObject
                        val range = diagnostic["range"]?.jsonObject?.get("start")?.jsonObject ?: return@mapNotNull null
                        Problem(
                            file,
                            range["line"]?.jsonPrimitive?.intOrNull?.plus(1) ?: 1,
                            range["character"]?.jsonPrimitive?.intOrNull?.plus(1) ?: 1,
                            diagnostic["message"]?.jsonPrimitive?.contentOrNull ?: "Diagnostic",
                            when (diagnostic["severity"]?.jsonPrimitive?.intOrNull) { 2 -> "warning"; 3 -> "info"; else -> "error" },
                        )
                    }
                    onDiagnostics(diagnostics)
                } else if (id != null && method != null) {
                    val response: JsonElement? = when (method) {
                        "workspace/configuration" -> {
                            val count = message["params"]?.jsonObject?.get("items")?.jsonArray?.size ?: 0
                            buildJsonArray { repeat(count) { add(JsonObject(emptyMap())) } }
                        }
                        "workspace/workspaceFolders" -> buildJsonArray {
                            add(buildJsonObject { put("uri", root.toURI().toString()); put("name", root.name) })
                        }
                        else -> null
                    }
                    scope.launch {
                        runCatching { send(buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", id)
                            put("result", response ?: JsonNull)
                        }) }
                    }
                }
            }
        } catch (error: Throwable) {
            if (scope.isActive) onLog("Language server stopped: ${error.message}")
        } finally {
            pending.values.forEach { it.cancel() }
            pending.clear()
        }
    }

    private fun readBytes(input: InputStream, length: Int): ByteArray? {
        val output = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(output, offset, length - offset)
            if (count < 0) return null
            offset += count
        }
        return output
    }

    private fun readHeaderLine(input: InputStream): String? {
        val bytes = mutableListOf<Byte>()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.isEmpty()) null else bytes.toByteArray().toString(Charsets.US_ASCII)
            if (value == '\n'.code) return bytes.toByteArray().toString(Charsets.US_ASCII).trimEnd('\r')
            bytes += value.toByte()
        }
    }

    suspend fun close() {
        if (process != null) {
            withTimeoutOrNull(1_000) { runCatching { request("shutdown", buildJsonObject {}) } }
            runCatching { notify("exit", buildJsonObject {}) }
        }
        process?.destroy()
        if (process?.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) == false) process?.destroyForcibly()
        process = null
        documentVersions.clear()
        scope.cancel()
    }

    private fun commandFor(language: String): List<String>? = when (language) {
        "rust" -> listOf("rust-analyzer")
        "kotlin" -> listOf("kotlin-language-server")
        "c", "cpp" -> listOf("clangd")
        "python" -> listOf("pyright-langserver", "--stdio")
        "typescript", "javascript" -> listOf("typescript-language-server", "--stdio")
        else -> null
    }

    private fun findExecutable(name: String): String? {
        val paths = listOf(
            File(Sandbox.prefix(application), "bin").absolutePath,
            "/system/bin",
        )
        return paths.asSequence().map { File(it, name) }.firstOrNull { it.canExecute() }?.absolutePath
            ?: System.getenv("PATH").orEmpty().split(':').asSequence().map { File(it, name) }.firstOrNull { it.canExecute() }?.absolutePath
    }
}

private fun kotlinx.serialization.json.JsonArrayBuilder.addString(value: String) {
    add(kotlinx.serialization.json.JsonPrimitive(value))
}
