package com.sayuki.dangolabs.ide

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sayuki.dangolabs.ide.ui.parseColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.URI

@Serializable
data class IdeSettings(
    val theme: String = "Dark+",
    val fontFamily: String = "JetBrains Mono",
    val customFontPath: String? = null,
    val fontSize: Float = 14f,
    val density: Float = 1f,
    val accent: String? = null,
    val showMinimap: Boolean = true,
    val reduceMotion: Boolean = false,
    val panelPosition: String = "bottom",
    val sidebarPosition: String = "left",
    val keybindings: Map<String, String> = emptyMap(),
    val importedColors: Map<String, String> = emptyMap(),
    val importedSyntax: Map<String, String> = emptyMap(),
)

@Serializable
private data class SavedDocument(
    val path: String,
    val draft: String? = null,
)

@Serializable
private data class SavedSession(
    val paths: List<String> = emptyList(),
    val documents: List<SavedDocument> = emptyList(),
    val active: String? = null,
    val workspace: String? = null,
    val safUri: String? = null,
    val split: String? = null,
    val terminals: List<String> = emptyList(),
    val terminalSplit: Int? = null,
)

data class SearchResult(val file: File, val line: Int, val column: Int, val preview: String, val start: Int)
data class Problem(val file: String, val line: Int, val column: Int, val message: String, val severity: String)

class IdeViewModel(application: Application) : AndroidViewModel(application) {
    val context = application
    val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    val documents = mutableStateListOf<EditorDocument>()
    var activeDocumentId by mutableStateOf<String?>(null)
    var splitDocumentId by mutableStateOf<String?>(null)
    var workspace by mutableStateOf(Sandbox.workspace(application))
        private set
    var workspaceVersion by mutableStateOf(0)
        private set
    var settings by mutableStateOf(loadSettings())
        private set
    var status by mutableStateOf("Ready")
    var error by mutableStateOf<String?>(null)
    var activeView by mutableStateOf("explorer")
    var activePanel by mutableStateOf("terminal")
    var panelVisible by mutableStateOf(true)
    var sidebarVisible by mutableStateOf(true)
    var searchResults by mutableStateOf<List<SearchResult>>(emptyList())
    var searching by mutableStateOf(false)
    var problems by mutableStateOf<List<Problem>>(emptyList())
    var buildOutput by mutableStateOf("")
    var running by mutableStateOf(false)
    var lsp by mutableStateOf<LspClient?>(null)
        private set
    var lspStatus by mutableStateOf("LSP stopped")
    var pendingClose by mutableStateOf<EditorDocument?>(null)
    val terminals = TerminalController(application)
    val packages = PackageController(application)
    private var restoredActivePath: String? = null
    private val restoringPaths = mutableSetOf<String>()
    private val restoringDrafts = mutableMapOf<String, String>()
    private var safTree: Uri? = null
    private var safCache: File? = null
    private var searchGeneration = 0L

    val activeDocument: EditorDocument? get() = documents.firstOrNull { it.id == activeDocumentId } ?: documents.firstOrNull()
    val splitDocument: EditorDocument? get() = documents.firstOrNull { it.id == splitDocumentId }

    init {
        restoreSession()
    }

    fun openFile(file: File, split: Boolean = false, line: Int? = null, column: Int = 1) {
        if (!file.isFile) return
        val restoring = restoringPaths.remove(file.absolutePath)
        documents.firstOrNull { it.path == file.absolutePath }?.let {
            selectOpenedDocument(it, split, restoring)
            if (line != null) goToLine(it, line, column)
            return
        }
        viewModelScope.launch {
            runCatching {
                val text = withContext(Dispatchers.IO) { file.readText() }
                val afterSave = safWriteBack(file)
                val draft = restoringDrafts.remove(file.absolutePath)
                EditorDocument(path = file.absolutePath, initialText = text, afterSave = afterSave).also { document ->
                    document.open()
                    if (draft != null && draft != text) document.update(TextFieldValue(draft))
                }
            }.onSuccess { document ->
                documents += document
                selectOpenedDocument(document, split, restoring)
                if (line != null) goToLine(document, line, column)
                status = "Opened ${document.name}"
            }.onFailure(::report)
        }
    }

    private fun selectOpenedDocument(document: EditorDocument, split: Boolean, restoring: Boolean) {
        if (restoring) {
            if (split) splitDocumentId = document.id
            if (document.path == restoredActivePath || (activeDocumentId == null && !split)) activeDocumentId = document.id
        } else if (split) {
            splitDocumentId = document.id
        } else {
            activeDocumentId = document.id
        }
    }

    fun openSaf(tree: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (failure: Throwable) {
            report(failure)
            return
        }
        val root = DocumentFile.fromTreeUri(context, tree) ?: run {
            report(IllegalArgumentException("Cannot open the selected document tree"))
            return
        }
        val cache = File(context.cacheDir, "saf/${tree.toString().hashCode().toUInt().toString(16)}").apply { mkdirs() }
        safTree = tree
        safCache = cache
        workspace = cache
        workspaceVersion++
        status = "Importing ${root.name ?: "external folder"}"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { copySafVisible(root, cache) }
                .onSuccess {
                    withContext(Dispatchers.Main) {
                        workspaceVersion++
                        status = "Opened ${root.name ?: "external folder"}"
                    }
                }
                .onFailure(::report)
        }
    }

    private fun copySafVisible(source: DocumentFile, destination: File) {
        source.listFiles().forEach { child ->
            val target = File(destination, child.name ?: return@forEach)
            if (child.isDirectory) {
                target.mkdirs()
                copySafVisible(child, target)
            } else if (child.isFile) {
                runCatching {
                    context.contentResolver.openInputStream(child.uri)?.use { input -> target.outputStream().use(input::copyTo) }
                }.onFailure(::report)
            }
        }
    }

    private fun safWriteBack(file: File): (suspend () -> Unit)? {
        val tree = safTree ?: return null
        val cache = safCache ?: return null
        val relative = runCatching { file.relativeTo(cache) }.getOrNull() ?: return null
        if (relative.path.startsWith("..")) return null
        return {
            withContext(Dispatchers.IO) {
                val document = safDocument(file, create = true) ?: throw IOException("Cannot create ${file.name} in the external folder")
                context.contentResolver.openOutputStream(document.uri, "wt")?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IOException("Cannot write ${file.name} to the external folder")
            }
        }
    }

    private fun safDocument(file: File, create: Boolean = false): DocumentFile? {
        val tree = safTree ?: return null
        val cache = safCache ?: return null
        val relative = runCatching { file.relativeTo(cache) }.getOrNull() ?: return null
        if (relative.path.startsWith("..")) return null
        var document = DocumentFile.fromTreeUri(context, tree) ?: return null
        val segments = relative.path.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return document
        segments.forEachIndexed { index, segment ->
            val existing = document.findFile(segment)
            document = when {
                existing != null -> existing
                !create -> return null
                index == segments.lastIndex && !file.isDirectory -> document.createFile("application/octet-stream", segment)
                else -> document.createDirectory(segment)
            } ?: return null
        }
        return document
    }

    private fun copySafDocument(source: DocumentFile, destination: DocumentFile) {
        val name = source.name ?: throw IOException("External document has no name")
        if (source.isDirectory) {
            val target = destination.findFile(name)?.takeIf { it.isDirectory } ?: destination.createDirectory(name) ?: throw IOException("Cannot create external folder $name")
            source.listFiles().forEach { copySafDocument(it, target) }
        } else {
            val target = destination.findFile(name) ?: destination.createFile(source.type ?: "application/octet-stream", name) ?: throw IOException("Cannot create external file $name")
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { output ->
                context.contentResolver.openInputStream(source.uri)?.use { input -> input.copyTo(output) } ?: throw IOException("Cannot read external file $name")
            } ?: throw IOException("Cannot write external file $name")
        }
    }

    fun newFile(name: String, parent: File = workspace) {
        if (name.isBlank() || name.contains('/') || name.contains('\\')) {
            report(IllegalArgumentException("Enter a file name without path separators")); return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val file = File(parent, name)
                if (!file.createNewFile()) throw IOException("File already exists: $name")
                if (safTree != null) {
                    try {
                        safDocument(file, create = true) ?: throw IOException("Cannot create $name in the external folder")
                    } catch (failure: Throwable) {
                        file.delete()
                        throw failure
                    }
                }
                file
            }.onSuccess { withContext(Dispatchers.Main) { workspaceVersion++; openFile(it) } }.onFailure(::report)
        }
    }

    fun newFolder(name: String, parent: File = workspace) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                require(name.isNotBlank() && !name.contains('/') && !name.contains('\\')) { "Invalid folder name" }
                val folder = File(parent, name)
                if (folder.exists() || !folder.mkdir()) throw IOException("Cannot create $name")
                if (safTree != null) {
                    try {
                        safDocument(folder, create = true) ?: throw IOException("Cannot create $name in the external folder")
                    } catch (failure: Throwable) {
                        folder.delete()
                        throw failure
                    }
                }
                withContext(Dispatchers.Main) { workspaceVersion++ }
            }.onFailure(::report)
        }
    }

    fun rename(file: File, name: String) {
        if (documents.any { it.dirty && isWithin(it.path, file) }) {
            error = "Save open files before renaming ${file.name}"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                require(name.isNotBlank() && !name.contains('/') && !name.contains('\\')) { "Invalid name" }
                val destination = File(file.parentFile, name)
                require(!destination.exists()) { "Destination already exists: $name" }
                val external = if (safTree != null) safDocument(file) else null
                if (safTree != null && external?.renameTo(name) != true) throw IOException("Cannot rename ${file.name} in the external folder")
                if (!file.renameTo(destination)) {
                    external?.renameTo(file.name)
                    throw IOException("Cannot rename ${file.name}")
                }
                destination
            }.onSuccess { destination ->
                withContext(Dispatchers.Main) {
                    documents.filter { isWithin(it.path, file) }.toList().forEach { old ->
                        val relative = old.path.removePrefix(file.absolutePath).trimStart(File.separatorChar)
                        closeDocument(old)
                        openFile(File(destination, relative))
                    }
                    workspaceVersion++
                }
            }.onFailure(::report)
        }
    }

    fun delete(file: File) {
        if (documents.any { it.dirty && isWithin(it.path, file) }) {
            error = "Save or close open files before deleting ${file.name}"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (safTree != null && safDocument(file)?.delete() != true) throw IOException("Cannot delete ${file.name} in the external folder")
                if (!file.deleteRecursively()) throw IOException("Cannot delete ${file.name}")
            }
                .onSuccess { withContext(Dispatchers.Main) { documents.filter { isWithin(it.path, file) }.toList().forEach(::closeDocument); workspaceVersion++ } }
                .onFailure(::report)
        }
    }

    fun move(file: File, destinationDirectory: File) {
        if (documents.any { it.dirty && isWithin(it.path, file) }) {
            error = "Save open files before moving ${file.name}"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                require(destinationDirectory.isDirectory) { "Destination is not a folder" }
                val destination = File(destinationDirectory, file.name)
                require(destination.absolutePath != file.absolutePath) { "File is already in this folder" }
                require(!destination.exists()) { "Destination already exists: ${file.name}" }
                require(!isWithin(destinationDirectory.absolutePath, file)) { "Cannot move a folder into itself" }
                val safSource = safDocument(file)
                val safDestination = safDocument(destinationDirectory)
                if (safSource != null && safDestination != null) {
                    try {
                        copySafDocument(safSource, safDestination)
                    } catch (failure: Throwable) {
                        safDocument(destination)?.delete()
                        throw failure
                    }
                }
                if (!file.renameTo(destination)) {
                    if (safSource != null) safDocument(destination)?.delete()
                    throw IOException("Cannot move ${file.name}")
                }
                if (safSource != null && !safSource.delete()) {
                    val restored = destination.renameTo(file)
                    safDocument(destination)?.delete()
                    if (!restored) throw IOException("External move failed and the local file could not be restored: ${file.name}")
                    throw IOException("Cannot remove the original external document")
                }
                destination
            }.onSuccess { destination ->
                withContext(Dispatchers.Main) {
                    documents.filter { isWithin(it.path, file) }.toList().forEach { old ->
                        val relative = old.path.removePrefix(file.absolutePath).trimStart(File.separatorChar)
                        closeDocument(old)
                        openFile(File(destination, relative))
                    }
                    workspaceVersion++
                }
            }
                .onFailure(::report)
        }
    }

    fun save(document: EditorDocument? = activeDocument) {
        document ?: return
        viewModelScope.launch { runCatching { document.save(); status = "Saved ${document.name}" }.onFailure(::report) }
    }

    fun requestClose(document: EditorDocument) {
        if (document.dirty) pendingClose = document else closeDocument(document)
    }

    fun discardAndClose() {
        pendingClose?.let(::closeDocument)
        pendingClose = null
    }

    fun saveAndClose() {
        val document = pendingClose ?: return
        viewModelScope.launch { runCatching { document.save(); closeDocument(document); pendingClose = null }.onFailure(::report) }
    }

    fun closeDocument(document: EditorDocument) {
        documents.remove(document)
        if (activeDocumentId == document.id) activeDocumentId = documents.firstOrNull()?.id
        if (splitDocumentId == document.id) splitDocumentId = null
        viewModelScope.launch { document.close() }
    }

    fun split() {
        splitDocumentId = if (splitDocumentId == null) activeDocument?.id else null
    }

    fun updateActive(value: TextFieldValue, secondary: Boolean = false) {
        val document = if (secondary) splitDocument else activeDocument
        document ?: return
        viewModelScope.launch { runCatching { document.update(value); lsp?.didChange(document) }.onFailure(::report) }
    }

    fun updateWithCursors(document: EditorDocument, value: TextFieldValue, cursors: List<Int>, onUpdated: (List<Int>) -> Unit) {
        if (cursors.isEmpty()) {
            viewModelScope.launch { runCatching { document.update(value); lsp?.didChange(document) }.onFailure(::report) }
            return
        }
        viewModelScope.launch {
            runCatching {
                val old = document.text.text
                val new = value.text
                var prefix = 0
                while (prefix < minOf(old.length, new.length) && old[prefix] == new[prefix]) prefix++
                var suffix = 0
                while (suffix < old.length - prefix && suffix < new.length - prefix && old[old.lastIndex - suffix] == new[new.lastIndex - suffix]) suffix++
                val oldEnd = old.length - suffix
                val inserted = new.substring(prefix, new.length - suffix)
                if (oldEnd != prefix || inserted.isEmpty() || !value.selection.collapsed) {
                    document.update(value)
                    lsp?.didChange(document)
                    emptyList()
                } else {
                    val adjusted = cursors.distinct().filter { position ->
                        position >= 0 && position <= old.length && position != prefix && position !in (prefix + 1)..oldEnd &&
                            !(position > 0 && position < old.length && old[position - 1].isHighSurrogate() && old[position].isLowSurrogate())
                    }.map { position -> if (position > prefix) position + inserted.length else position }
                    var combined = new
                    adjusted.sortedDescending().forEach { position -> combined = combined.replaceRange(position, position, inserted) }
                    document.update(value.copy(text = combined))
                    lsp?.didChange(document)
                    adjusted.map { it + inserted.length }.sorted()
                }
            }.onSuccess(onUpdated).onFailure(::report)
        }
    }

    fun goToLine(line: Int, column: Int = 1) {
        goToLine(activeDocument ?: return, line, column)
    }

    fun goToLine(document: EditorDocument, line: Int, column: Int = 1) {
        val lines = document.text.text.lines()
        if (line !in 1..lines.size) { error = "Line $line is outside the document"; return }
        val offset = lines.take(line - 1).sumOf { it.length + 1 } + (column - 1).coerceIn(0, lines[line - 1].removeSuffix("\r").length)
        document.setSelection(TextRange(offset))
    }

    fun globalSearch(query: String, regex: Boolean = false, caseSensitive: Boolean = false) {
        val generation = ++searchGeneration
        if (query.isEmpty()) { searchResults = emptyList(); searching = false; return }
        searching = true
        val root = workspace
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val expression = if (regex) query else Regex.escape(query)
                val matcher = Regex(expression, setOfNotNull(RegexOption.MULTILINE, if (!caseSensitive) RegexOption.IGNORE_CASE else null))
                val results = mutableListOf<SearchResult>()
                val files = root.walkTopDown().filter { it.isFile && it.length() <= 2_000_000 && !it.path.contains("/.git/") && !it.path.contains("/build/") }
                search@ for (file in files) {
                    val text = runCatching { file.readText() }.getOrNull() ?: continue
                    if ('\u0000' in text) continue
                    var line = 1
                    var lineStart = 0
                    var scanned = 0
                    for (match in matcher.findAll(text)) {
                        if (results.size >= 1_000) break@search
                        while (scanned < match.range.first) {
                            if (text[scanned] == '\n') {
                                line++
                                lineStart = scanned + 1
                            }
                            scanned++
                        }
                        var lineEnd = text.indexOf('\n', match.range.first)
                        if (lineEnd < 0) lineEnd = text.length
                        val preview = text.substring(lineStart, lineEnd).trim()
                        results += SearchResult(file, line, match.range.first - lineStart + 1, preview, match.range.first)
                    }
                }
                results as List<SearchResult>
            }.onSuccess { results ->
                withContext(Dispatchers.Main) {
                    if (generation == searchGeneration) {
                        searchResults = results
                        searching = false
                        activeView = "search"
                    }
                }
            }.onFailure { failure ->
                withContext(Dispatchers.Main) {
                    if (generation == searchGeneration) {
                        searching = false
                        report(failure)
                    }
                }
            }
        }
    }

    fun createProject(name: String, type: String) {
        if (!name.matches(Regex("[A-Za-z0-9_-]+"))) { error = "Project names may contain letters, digits, _ and -"; return }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val directory = File(workspace, name)
                if (!directory.mkdirs()) throw IOException("Project already exists: $name")
                val files = mutableMapOf<String, String>()
                val main: String
                when (type) {
                    "Cargo" -> {
                        files["Cargo.toml"] = "[package]\nname = \"${name.lowercase().replace('_', '-')}\"\nversion = \"0.1.0\"\nedition = \"2021\"\n"
                        files["src/main.rs"] = "fn main() {\n    println!(\"Hello from $name\");\n}\n"
                        main = "src/main.rs"
                    }
                    "npm" -> {
                        files["package.json"] = "{\n  \"name\": \"${name.lowercase()}\",\n  \"private\": true,\n  \"version\": \"1.0.0\",\n  \"scripts\": { \"build\": \"node scripts/build.js\", \"start\": \"node dist/main.js\" }\n}\n"
                        files["src/main.js"] = "console.log('Hello from $name');\n"
                        files["scripts/build.js"] = "const fs = require('fs');\nfs.mkdirSync('dist', { recursive: true });\nfs.copyFileSync('src/main.js', 'dist/main.js');\n"
                        main = "src/main.js"
                    }
                    "CMake" -> {
                        files["CMakeLists.txt"] = "cmake_minimum_required(VERSION 3.22)\nproject($name C)\nadd_executable($name src/main.c)\n"
                        files["src/main.c"] = "#include <stdio.h>\n\nint main(void) {\n    puts(\"Hello from $name\");\n    return 0;\n}\n"
                        main = "src/main.c"
                    }
                    "Make" -> {
                        files["Makefile"] = "CC ?= clang\nCFLAGS ?= -O2 -Wall -Wextra\n\n$name: src/main.c\n\t\$(CC) \$(CFLAGS) -o \$@ \$<\n\nclean:\n\trm -f $name\n"
                        files["src/main.c"] = "#include <stdio.h>\n\nint main(void) {\n    puts(\"Hello from $name\");\n    return 0;\n}\n"
                        main = "src/main.c"
                    }
                    else -> {
                        files["settings.gradle.kts"] = "rootProject.name = \"$name\"\n"
                        files["build.gradle.kts"] = "plugins { java }\nrepositories { mavenCentral() }\ntasks.test { useJUnitPlatform() }\n"
                        files["gradlew"] = "#!/system/bin/sh\nexec gradle \"\$@\"\n"
                        files["src/main/java/Main.java"] = "public final class Main {\n    public static void main(String[] args) {\n        System.out.println(\"Hello from $name\");\n    }\n}\n"
                        main = "src/main/java/Main.java"
                    }
                }
                files["README.md"] = "# $name\n\nGenerated $type project. Build with the Run panel after installing the matching SDK.\n"
                files.forEach { (relative, content) ->
                    val target = File(directory, relative)
                    target.parentFile?.mkdirs()
                    target.writeText(content)
                    if (relative == "gradlew") target.setExecutable(true)
                }
                directory to main
            }.onSuccess { (directory, main) ->
                withContext(Dispatchers.Main) {
                    workspaceVersion++
                    workspace = directory
                    openFile(File(directory, main))
                }
            }.onFailure(::report)
        }
    }

    fun runBuild(command: String, resultPanel: String = "problems") {
        if (command.isBlank() || running) return
        running = true
        buildOutput = ""
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                Sandbox.prepare(context)
                val process = ProcessBuilder("/system/bin/sh", "-c", command).directory(workspace)
                    .redirectErrorStream(true).apply { environment().putAll(Sandbox.terminalConfiguration(context).env.associate { it[0] to it[1] }) }.start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                if (exit != 0) throw IOException("Build exited with $exit\n$output")
                output
            }.onSuccess { withContext(Dispatchers.Main) { buildOutput = it; problems = parseProblems(it); running = false; activePanel = resultPanel; panelVisible = true } }
                .onFailure { withContext(Dispatchers.Main) { buildOutput = it.message.orEmpty(); problems = parseProblems(buildOutput); running = false; activePanel = resultPanel; panelVisible = true; report(it) } }
        }
    }

    fun runGit(arguments: List<String>) {
        require(arguments.all { it.isNotBlank() }) { "Git arguments cannot be blank" }
        runBuild("git ${arguments.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }}", resultPanel = "output")
    }

    fun updateSettings(value: IdeSettings) {
        runCatching { validateSettings(value) }.onFailure { report(it); return }
        settings = value
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { atomicWrite(File(context.filesDir, "settings.json"), json.encodeToString(IdeSettings.serializer(), value)) }.onFailure(::report)
        }
    }

    fun updateRawSettings(raw: String) {
        runCatching { json.decodeFromString<IdeSettings>(raw) }.onSuccess(::updateSettings).onFailure(::report)
    }

    fun rawSettings(): String = json.encodeToString(IdeSettings.serializer(), settings)

    fun importTheme(raw: String) {
        viewModelScope.launch {
            runCatching {
                val tree = Json.parseToJsonElement(raw).jsonObject
                val colors = tree["colors"]?.jsonObject?.mapNotNull { (key, value) -> value.jsonPrimitive.contentOrNull?.let { key to it } }?.toMap().orEmpty()
                val name = tree["name"]?.jsonPrimitive?.contentOrNull ?: "Imported"
                val syntax = importTokenColors(tree)
                settings.copy(theme = name, importedColors = colors, importedSyntax = syntax)
            }.onSuccess(::updateSettings).onFailure(::report)
        }
    }

    private fun loadSettings(): IdeSettings {
        val file = File(context.filesDir, "settings.json")
        return runCatching {
            if (file.exists()) Json.decodeFromString<IdeSettings>(file.readText()).also(::validateSettings) else IdeSettings()
        }.getOrDefault(IdeSettings())
    }

    fun restartLsp() {
        val document = activeDocument ?: run { error = "Open a source file before starting LSP"; return }
        val language = languageFor(document.path) ?: run { error = "No language server is configured for ${document.name}"; return }
        viewModelScope.launch(Dispatchers.IO) {
            lspStatus = "Starting $language language server"
            Sandbox.prepare(context)
            lsp?.close()
            val client = LspClient(context, workspace, language, onDiagnostics = { problems = it }, onLog = { message -> buildOutput += message + "\n" })
            lsp = client
            runCatching { client.start(); client.didOpen(document) }
                .onSuccess { lspStatus = "$language language server running"; activePanel = "problems"; panelVisible = true }
                .onFailure { lspStatus = "LSP failed"; report(it) }
        }
    }

    fun goToDefinition() {
        val document = activeDocument ?: return
        val client = lsp ?: run { restartLsp(); return }
        viewModelScope.launch {
            runCatching {
                val result = client.definition(document)
                val location = when (result) {
                    is kotlinx.serialization.json.JsonArray -> result.firstOrNull()
                    else -> result
                }?.jsonObject ?: throw IOException("No definition found")
                val uri = location["targetUri"]?.jsonPrimitive?.contentOrNull ?: location["uri"]?.jsonPrimitive?.contentOrNull
                val range = (location["targetRange"] ?: location["range"])?.jsonObject
                val start = range?.jsonObject?.get("start")?.jsonObject
                val line = start?.get("line")?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.plus(1)
                val character = start?.get("character")?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.plus(1) ?: 1
                if (uri != null && line != null) {
                    withContext(Dispatchers.Main) { openFile(File(URI(uri)), line = line, column = character) }
                }
            }.onFailure(::report)
        }
    }

    fun persistSession() {
        val savedDocuments = documents.map { SavedDocument(it.path, if (it.dirty) it.text.text else null) }
        val activePath = activeDocument?.path
        val splitPath = splitDocument?.path
        val workspacePath = workspace.absolutePath
        val terminalSplit = terminals.splitId.value?.let { id -> terminals.sessions.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val session = SavedSession(documents = savedDocuments, active = activePath, workspace = workspacePath, safUri = safTree?.toString(), split = splitPath, terminals = terminals.exportStates(), terminalSplit = terminalSplit)
                atomicWrite(File(context.filesDir, "session.json"), json.encodeToString(SavedSession.serializer(), session))
            }.onFailure(::report)
        }
    }

    private fun restoreSession() {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(context.filesDir, "session.json")
            val session = runCatching { json.decodeFromString<SavedSession>(file.readText()) }.getOrNull() ?: return@launch
            val tree = session.safUri?.let(Uri::parse)
            var externalCache: File? = null
            if (tree != null) {
                val root = DocumentFile.fromTreeUri(context, tree)
                if (root != null) {
                    val cache = File(context.cacheDir, "saf/${tree.toString().hashCode().toUInt().toString(16)}").apply { mkdirs() }
                    runCatching { copySafVisible(root, cache) }.onSuccess { externalCache = cache }.onFailure(::report)
                }
            }
            withContext(Dispatchers.Main) {
                restoredActivePath = session.active
                if (externalCache != null) {
                    workspace = externalCache!!
                    safTree = tree
                    safCache = externalCache
                } else {
                    session.workspace?.let { path -> File(path).takeIf { it.isDirectory }?.let { workspace = it } }
                    safTree = null
                    safCache = null
                }
                val savedDocuments = session.documents.ifEmpty { session.paths.map { SavedDocument(it) } }
                restoringDrafts += savedDocuments.mapNotNull { document -> document.draft?.let { document.path to it } }
                restoringPaths += savedDocuments.map { it.path }
                savedDocuments.forEach { document -> File(document.path).takeIf { it.isFile }?.let { openFile(it, split = document.path == session.split, line = null) } }
                session.terminals.forEachIndexed { index, state -> terminals.restore(state, split = index == session.terminalSplit) }
            }
        }
    }

    private fun report(throwable: Throwable) {
        error = throwable.message ?: throwable.javaClass.simpleName
        status = "Error"
    }

    fun dismissError() { error = null }

    override fun onCleared() {
        close()
        super.onCleared()
    }

    fun close() {
        val client = lsp
        lsp = null
        if (client != null) kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { client.close() }
        documents.forEach { viewModelScope.launch { it.close() } }
        terminals.close()
        packages.close()
    }
}

private fun validateSettings(settings: IdeSettings) {
    require(settings.fontSize.isFinite() && settings.fontSize in 8f..48f) { "Font size must be between 8 and 48 sp" }
    require(settings.density.isFinite() && settings.density in 0.6f..2f) { "UI density must be between 0.6 and 2.0" }
    require(settings.panelPosition in setOf("bottom", "right")) { "Panel position must be bottom or right" }
    require(settings.sidebarPosition in setOf("left", "right")) { "Sidebar position must be left or right" }
    require(settings.theme.isNotBlank()) { "Theme name cannot be blank" }
    settings.accent?.let(::parseColor)
    settings.importedColors.values.forEach(::parseColor)
    settings.importedSyntax.values.forEach(::parseColor)
}

private fun isWithin(path: String, parent: File): Boolean =
    path == parent.absolutePath || path.startsWith(parent.absolutePath + File.separator)

private fun importTokenColors(theme: kotlinx.serialization.json.JsonObject): Map<String, String> {
    val result = mutableMapOf<String, String>()
    val tokenColors = theme["tokenColors"] as? kotlinx.serialization.json.JsonArray ?: return emptyMap()
    tokenColors.forEach { token ->
        val item = token as? kotlinx.serialization.json.JsonObject ?: return@forEach
        val color = item["settings"]?.jsonObject?.get("foreground")?.jsonPrimitive?.contentOrNull ?: return@forEach
        val scope = item["scope"]
        val scopes = when (scope) {
            is kotlinx.serialization.json.JsonArray -> scope.mapNotNull { it.jsonPrimitive.contentOrNull }
            else -> listOfNotNull(scope?.jsonPrimitive?.contentOrNull)
        }
        scopes.flatMap { it.split(',') }.map(String::trim).forEach { name ->
            val kind = when {
                name.startsWith("comment") -> "comment"
                name.startsWith("string") -> "string"
                name.startsWith("constant.numeric") -> "number"
                name.startsWith("entity.name.type") || name.startsWith("support.type") -> "type"
                name.startsWith("entity.name.function") || name.startsWith("support.function") -> "function"
                name.startsWith("variable.property") || name.startsWith("meta.property") -> "property"
                name.startsWith("keyword.operator") -> "operator"
                name.startsWith("punctuation") -> "punctuation"
                name.startsWith("entity.name.tag") -> "tag"
                name.startsWith("entity.other.attribute-name") -> "attribute"
                name.startsWith("variable") -> "variable"
                name.startsWith("keyword") || name.startsWith("storage") -> "keyword"
                else -> null
            }
            if (kind != null) result[kind] = color
        }
    }
    return result
}

private fun parseProblems(output: String): List<Problem> {
    val pattern = Regex("^(.*?):(\\d+)(?::(\\d+))?:?\\s*(?:(error|warning):)?\\s*(.+)$")
    return output.lineSequence().mapNotNull { line ->
        val match = pattern.find(line.trim()) ?: return@mapNotNull null
        val path = match.groupValues[1]
        if (path.isBlank()) return@mapNotNull null
        Problem(path, match.groupValues[2].toInt(), match.groupValues[3].toIntOrNull() ?: 1, match.groupValues[5], match.groupValues[4].ifEmpty { "error" })
    }.toList()
}

private fun atomicWrite(file: File, content: String) {
    file.parentFile?.mkdirs()
    val temporary = File(file.parentFile, ".${file.name}.tmp")
    temporary.writeText(content)
    if (!temporary.renameTo(file)) {
        temporary.delete()
        throw IOException("Cannot replace ${file.name}")
    }
}
