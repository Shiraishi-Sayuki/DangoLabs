package com.sayuki.dangolabs.ide.ui

import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sayuki.dangolabs.ide.InstalledPackage
import com.sayuki.dangolabs.ide.IdeViewModel
import com.sayuki.dangolabs.ide.Sandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun Sidebar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    Column(Modifier.fillMaxSize().background(colors.sidebar).padding(8.dp)) {
        Text(model.activeView.uppercase(), color = colors.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(8.dp))
        when (model.activeView) {
            "search" -> SearchSidebar(model)
            "run" -> RunSidebar(model)
            "packages" -> PackagesSidebar(model)
            "settings" -> SettingsSidebar(model)
            else -> ExplorerSidebar(model)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExplorerSidebar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    var dialog by remember { mutableStateOf<Pair<String, File?>?>(null) }
    var expanded by remember { mutableStateOf(setOf(model.workspace.absolutePath)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(model.workspace.name.ifEmpty { model.workspace.path }, color = colors.foreground, modifier = Modifier.weight(1f), maxLines = 1)
        IconButton(onClick = { dialog = "file" to model.workspace }, Modifier.size(28.dp)) { Icon(Icons.Default.Add, "New file", tint = colors.foreground) }
        IconButton(onClick = { dialog = "folder" to model.workspace }, Modifier.size(28.dp)) { Icon(Icons.Default.Folder, "New folder", tint = colors.foreground) }
    }
    val files = remember(model.workspace, model.workspaceVersion) {
        model.workspace.listFiles()?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }) ?: emptyList()
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(files, key = { it.absolutePath }) { file ->
            FileRow(model, file, 0, expanded, { expanded = it }, { dialog = it })
        }
    }
    dialog?.let { (kind, target) ->
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(when (kind) { "file" -> "New file"; "folder" -> "New folder"; "rename" -> "Rename ${target?.name}"; else -> "Delete ${target?.name}" }) },
            text = {
                if (kind == "delete") Text("This permanently deletes the selected file or folder and its contents.")
                else OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
            },
            confirmButton = { TextButton(onClick = {
                target ?: return@TextButton
                when (kind) {
                    "file" -> model.newFile(name, target)
                    "folder" -> model.newFolder(name, target)
                    "rename" -> model.rename(target, name)
                    "delete" -> model.delete(target)
                }
                dialog = null
            }) { Text(if (kind == "delete") "Delete" else "Create") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    model: IdeViewModel,
    file: File,
    depth: Int,
    expanded: Set<String>,
    onExpanded: (Set<String>) -> Unit,
    onDialog: (Pair<String, File?>) -> Unit,
) {
    val colors = LocalIdeColors.current
    var menu by remember { mutableStateOf(false) }
    val isExpanded = file.absolutePath in expanded
    val dropTarget = remember(file.absolutePath) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                if (!file.isDirectory) return false
                val path = event.toAndroidDragEvent().clipData?.getItemAt(0)?.text?.toString() ?: return false
                val source = File(path)
                if (source.absolutePath != file.absolutePath && !file.absolutePath.startsWith(source.absolutePath + "/")) model.move(source, file)
                return true
            }
        }
    }
    Column {
        Row(
            Modifier.fillMaxWidth().height(34.dp).clickable {
                if (file.isDirectory) onExpanded(if (isExpanded) expanded - file.absolutePath else expanded + file.absolutePath) else model.openFile(file)
            }.dragAndDropSource(transferData = {
                DragAndDropTransferData(ClipData.newPlainText("DangoLabs file", file.absolutePath))
            }).dragAndDropTarget({ file.isDirectory }, dropTarget).padding(start = (depth * 14).dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (file.isDirectory) Icon(if (isExpanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight, null, tint = colors.muted, modifier = Modifier.size(18.dp))
            FileTypeIcon(file)
            Text(file.name, color = colors.foreground, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(4.dp), maxLines = 1)
            IconButton(onClick = { menu = true }, Modifier.size(26.dp)) { Text("⋮", color = colors.muted) }
            DropdownMenu(menu, { menu = false }) {
                if (file.isDirectory) {
                    DropdownMenuItem(text = { Text("New file") }, onClick = { onDialog("file" to file); menu = false })
                    DropdownMenuItem(text = { Text("New folder") }, onClick = { onDialog("folder" to file); menu = false })
                }
                DropdownMenuItem(text = { Text("Rename") }, onClick = { onDialog("rename" to file); menu = false })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { onDialog("delete" to file); menu = false })
            }
        }
        if (file.isDirectory && isExpanded) {
            val children = remember(file, isExpanded, model.workspaceVersion) { file.listFiles()?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() }) ?: emptyList() }
            children.forEach { child -> FileRow(model, child, depth + 1, expanded, onExpanded, onDialog) }
        }
    }
}

@Composable
private fun FileTypeIcon(file: File) {
    val colors = LocalIdeColors.current
    val color = when (file.extension.lowercase()) {
        "rs" -> Color(0xFFDEA584)
        "kt", "kts" -> Color(0xFF7F52FF)
        "java" -> Color(0xFFE76F00)
        "py" -> Color(0xFF3776AB)
        "js", "ts" -> Color(0xFFF0DB4F)
        "json", "toml", "yaml", "yml" -> Color(0xFF4EC9B0)
        else -> if (file.isDirectory) colors.accent else colors.muted
    }
    if (file.isDirectory) Icon(Icons.Default.Folder, "Folder", tint = color, modifier = Modifier.size(18.dp))
    else Text(file.extension.take(2).uppercase().ifEmpty { "·" }, color = color, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.size(18.dp))
}

@Composable
private fun SearchSidebar(model: IdeViewModel) {
    var query by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var caseSensitive by remember { mutableStateOf(false) }
    val colors = LocalIdeColors.current
    OutlinedTextField(query, { query = it; model.globalSearch(it, regex, caseSensitive) }, Modifier.fillMaxWidth(), label = { Text("Search workspace") }, singleLine = true)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(regex, { regex = it; model.globalSearch(query, it, caseSensitive) }); Text("Regex", fontSize = 11.sp)
        Checkbox(caseSensitive, { caseSensitive = it; model.globalSearch(query, regex, it) }); Text("Aa", fontSize = 11.sp)
    }
    if (model.searching) CircularProgressIndicator()
    LazyColumn {
        items(model.searchResults) { result ->
            Column(Modifier.fillMaxWidth().clickable { model.openFile(result.file, line = result.line, column = result.column) }.padding(6.dp)) {
                Text("${result.file.name}:${result.line}:${result.column}", color = colors.accent, fontSize = 11.sp)
                Text(result.preview, color = colors.foreground, fontSize = 12.sp, maxLines = 2)
            }
        }
    }
}

@Composable
private fun RunSidebar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    var command by remember { mutableStateOf("./gradlew assembleDebug") }
    var commit by remember { mutableStateOf("") }
    var projectName by remember { mutableStateOf("") }
    var branchName by remember { mutableStateOf("") }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Text("Build runner", color = colors.foreground, fontWeight = FontWeight.Bold) }
        item { OutlinedTextField(command, { command = it }, Modifier.fillMaxWidth(), label = { Text("Shell command") }) }
        item {
            Row {
                Button(onClick = { model.runBuild(command) }, enabled = !model.running) { Icon(Icons.Default.PlayArrow, null); Text("Run") }
                listOf("Gradle", "Cargo", "npm", "CMake", "Make").forEach { runner ->
                    TextButton(onClick = {
                        command = when (runner) {
                            "Gradle" -> "./gradlew assembleDebug"
                            "Cargo" -> "cargo build"
                            "npm" -> "npm run build"
                            "CMake" -> "cmake -S . -B build && cmake --build build"
                            else -> "make"
                        }
                    }) { Text(runner, fontSize = 10.sp) }
                }
            }
        }
        item { Text("New project", color = colors.foreground, fontWeight = FontWeight.Bold) }
        item { OutlinedTextField(projectName, { projectName = it }, Modifier.fillMaxWidth(), label = { Text("Project name") }, singleLine = true) }
        item { Row { listOf("Gradle", "Cargo", "npm", "CMake", "Make").forEach { type -> TextButton(onClick = { model.createProject(projectName, type) }, enabled = projectName.isNotBlank()) { Text(type, fontSize = 10.sp) } } } }
        item { Text(model.lspStatus, color = colors.muted, fontSize = 11.sp) }
        item { Row { TextButton(onClick = model::restartLsp) { Text("Start LSP") }; TextButton(onClick = model::goToDefinition) { Text("Definition") } } }
        item { Text("Git", color = colors.foreground, fontWeight = FontWeight.Bold) }
        item { Row {
            TextButton(onClick = { model.runGit(listOf("status", "--short")) }) { Text("Status") }
            TextButton(onClick = { model.runGit(listOf("diff")) }) { Text("Diff") }
            TextButton(onClick = { model.runGit(listOf("branch", "--show-current")) }) { Text("Branch") }
            TextButton(onClick = { model.runGit(listOf("pull", "--ff-only")) }) { Text("Pull") }
            TextButton(onClick = { model.runGit(listOf("push")) }) { Text("Push") }
        } }
        item { OutlinedTextField(branchName, { branchName = it }, Modifier.fillMaxWidth(), label = { Text("Branch name") }) }
        item { Row { TextButton(onClick = { if (branchName.isNotBlank()) model.runGit(listOf("checkout", branchName)) }) { Text("Checkout") }; TextButton(onClick = { if (branchName.isNotBlank()) model.runGit(listOf("checkout", "-b", branchName)) }) { Text("Create branch") } } }
        item { OutlinedTextField(commit, { commit = it }, Modifier.fillMaxWidth(), label = { Text("Commit message") }) }
        item { Button(onClick = { if (commit.isNotBlank()) model.runGit(listOf("commit", "-am", commit)) }, enabled = commit.isNotBlank()) { Text("Commit tracked changes") } }
        item { Text("SDK compatibility", color = colors.foreground, fontWeight = FontWeight.Bold) }
        item {
            val context = LocalContext.current
            val installedPackages = model.packages.installed.value
            val sdks by produceState(initialValue = emptyList(), model.workspace, model.buildOutput, installedPackages) {
                value = withContext(Dispatchers.IO) { detectSdks(context, installedPackages) }
            }
            Column {
                sdks.forEach { sdk ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, null, tint = if (sdk.installed) colors.success else colors.muted, modifier = Modifier.size(16.dp))
                        Text(sdk.name, Modifier.weight(1f).padding(4.dp), fontSize = 12.sp)
                        if (!sdk.installed) TextButton(onClick = { model.runBuild("dango install ${sdk.packageName}") }) { Text("Install") }
                    }
                }
            }
        }
    }
}

private data class SdkState(val name: String, val packageName: String, val installed: Boolean)

private fun detectSdks(context: android.content.Context, installedPackages: List<InstalledPackage>): List<SdkState> {
    val prefix = Sandbox.prefix(context)
    val bin = File(prefix, "bin")
    fun executable(vararg names: String) = names.any { name -> File(bin, name).canExecute() || File("/system/bin", name).canExecute() }
    fun managed(name: String) = installedPackages.any { it.name == name }
    fun directory(relative: String) = File(prefix, relative).isDirectory
    val androidHome = System.getenv("ANDROID_HOME")?.takeIf { File(it).isDirectory }
    return listOf(
        SdkState("Git", "git", managed("git") || executable("git")),
        SdkState("JDK", "jdk", managed("jdk") || executable("java")),
        SdkState("Kotlin", "kotlin", managed("kotlin") || executable("kotlinc")),
        SdkState("Rust", "rust", managed("rust") || executable("cargo", "rustc")),
        SdkState("Node", "node", managed("node") || executable("node")),
        SdkState("Python", "python", managed("python") || executable("python3", "python")),
        SdkState("Clang", "clang", managed("clang") || executable("clang")),
        SdkState("Android NDK", "android-ndk", managed("android-ndk") || directory("opt/android-ndk") || directory("ndk")),
        SdkState("CMake", "cmake", managed("cmake") || executable("cmake")),
        SdkState("Make", "make", managed("make") || executable("make")),
        SdkState("Android SDK", "android-sdk", managed("android-sdk") || androidHome != null || directory("opt/android-sdk")),
        SdkState("Android platform-tools", "android-platform-tools", managed("android-platform-tools") || executable("adb")),
        SdkState("Android build-tools", "android-build-tools", managed("android-build-tools") || executable("aapt2", "d8")),
        SdkState("Android platforms", "android-platforms", managed("android-platforms") || directory("opt/android-sdk/platforms")),
    )
}
