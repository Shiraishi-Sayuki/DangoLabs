package com.sayuki.dangolabs.ide.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.sayuki.dangolabs.ide.IdeViewModel
import com.sayuki.dangolabs.ide.R
import java.io.File

@Composable
fun DangoApp(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    var commandPalette by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val openFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.openSaf(uri)
    }
    LaunchedEffect(Unit) {
        showOnboarding = !File(context.filesDir, "settings.json").exists()
    }
    val paletteBlur by animateDpAsState(if (commandPalette) 6.dp else 0.dp, motionSpec(), label = "palette-blur")
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when {
            matchesShortcut(event, model.settings.keybindings["commandPalette"] ?: "ctrl+shift+p") -> { commandPalette = true; true }
            matchesShortcut(event, model.settings.keybindings["toggleSidebar"] ?: "ctrl+b") -> { model.sidebarVisible = !model.sidebarVisible; true }
            matchesShortcut(event, model.settings.keybindings["togglePanel"] ?: "ctrl+j") -> { model.panelVisible = !model.panelVisible; true }
            matchesShortcut(event, model.settings.keybindings["globalSearch"] ?: "ctrl+shift+f") -> { model.activeView = "search"; model.sidebarVisible = true; true }
            else -> false
        }
    }) {
        val compact = maxWidth < 700.dp
        val sidebarWidth by animateDpAsState(if (model.sidebarVisible) if (compact) (maxWidth * 0.82f).coerceAtMost(320.dp) else 270.dp else 0.dp, motionSpec(), label = "sidebar")
        Column(Modifier.fillMaxSize().blur(paletteBlur)) {
            Row(Modifier.fillMaxWidth().height(42.dp).background(colors.sidebar), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { model.sidebarVisible = !model.sidebarVisible }) { Icon(Icons.Default.Menu, "Toggle sidebar", tint = colors.foreground) }
                Text("DangoLabs", color = colors.foreground, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                Text(model.workspace.name, color = colors.muted, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                IconButton(onClick = { openFolder.launch(null) }) { Icon(Icons.Default.CreateNewFolder, "Open external folder", tint = colors.foreground) }
                IconButton(onClick = { model.save() }) { Icon(Icons.Default.Save, "Save", tint = colors.foreground) }
                IconButton(onClick = { commandPalette = true }) { Icon(Icons.Default.MoreVert, "Command palette", tint = colors.foreground) }
            }
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize()) {
                    if (model.settings.sidebarPosition != "right") {
                        ActivityBar(model)
                        if (!compact) Column(Modifier.width(sidebarWidth).fillMaxHeight()) { if (model.sidebarVisible) Sidebar(model) }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (model.settings.panelPosition == "right") {
                            Row(Modifier.weight(1f)) {
                                EditorContent(model, Modifier.weight(1f))
                                AnimatedVisibility(model.panelVisible, enter = slideInHorizontally(animationSpec = motionSpec()) { it }, exit = slideOutHorizontally(animationSpec = motionSpec()) { it }) {
                                    Box(Modifier.width(360.dp).fillMaxHeight()) { BottomPanel(model) }
                                }
                            }
                        } else {
                            EditorContent(model, Modifier.weight(1f))
                            AnimatedVisibility(model.panelVisible, enter = slideInVertically(animationSpec = motionSpec()) { it }, exit = slideOutVertically(animationSpec = motionSpec()) { it }) {
                                Box(Modifier.fillMaxWidth().height(280.dp)) { BottomPanel(model) }
                            }
                        }
                        StatusBar(model)
                    }
                    if (model.settings.sidebarPosition == "right") {
                        if (!compact) Column(Modifier.width(sidebarWidth).fillMaxHeight()) { if (model.sidebarVisible) Sidebar(model) }
                        ActivityBar(model)
                    }
                }
            }
        }
        if (compact && model.sidebarVisible) {
            val right = model.settings.sidebarPosition == "right"
            Box(
                Modifier.align(if (right) Alignment.TopEnd else Alignment.TopStart)
                    .width(sidebarWidth)
                    .fillMaxHeight()
                    .padding(top = 42.dp, start = if (right) 0.dp else 48.dp, end = if (right) 48.dp else 0.dp)
                    .graphicsLayer { shadowElevation = 16f }
                    .blur(paletteBlur),
            ) { Sidebar(model) }
        }
        if (commandPalette) CommandPalette(model) { commandPalette = false }
    }
    model.error?.let { message ->
        AlertDialog(onDismissRequest = model::dismissError, title = { Text("DangoLabs") }, text = { Text(message) }, confirmButton = { TextButton(onClick = model::dismissError) { Text("Dismiss") } })
    }
    model.terminals.error.value?.let { message ->
        LaunchedEffect(message) { model.error = message; model.terminals.error.value = null }
    }
    model.pendingClose?.let { document ->
        AlertDialog(
            onDismissRequest = { model.pendingClose = null },
            title = { Text("Save ${document.name}?") },
            text = { Text("Your changes will be lost if you close without saving.") },
            confirmButton = { TextButton(onClick = model::saveAndClose) { Text("Save") } },
            dismissButton = { Row { TextButton(onClick = model::discardAndClose) { Text("Discard") }; TextButton(onClick = { model.pendingClose = null }) { Text("Cancel") } } },
        )
    }
    if (showOnboarding) {
        var entered by remember { mutableStateOf(false) }
        val scale by animateFloatAsState(if (entered) 1f else 0.88f, motionSpec(), label = "onboarding-scale")
        LaunchedEffect(Unit) { entered = true }
        Dialog(onDismissRequest = {}) {
            Column(Modifier.fillMaxWidth().background(colors.sidebar).graphicsLayer { scaleX = scale; scaleY = scale; alpha = scale }.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.ic_launcher_foreground), "DangoLabs logo", Modifier.size(120.dp))
                Text("Code on Android. Keep your tools close.", color = colors.foreground, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("A native editor, verified packages and a real PTY in a private workspace.", color = colors.muted, modifier = Modifier.padding(vertical = 12.dp))
                Button(onClick = { model.updateSettings(model.settings); openFolder.launch(null); showOnboarding = false }) { Icon(Icons.Default.CreateNewFolder, null); Text("Open a device folder") }
                TextButton(onClick = { model.updateSettings(model.settings); showOnboarding = false; model.activeView = "explorer" }) { Text("Use the private workspace") }
            }
        }
    }
}

@Composable
private fun ActivityBar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    val actions = listOf(
        Triple("explorer", Icons.Default.Folder, "Explorer"),
        Triple("search", Icons.Default.Search, "Search"),
        Triple("run", Icons.Default.PlayArrow, "Run and SDKs"),
        Triple("packages", Icons.Default.Extension, "Extensions and packages"),
        Triple("settings", Icons.Default.Settings, "Settings"),
    )
    Column(Modifier.width(48.dp).fillMaxHeight().background(colors.activity), horizontalAlignment = Alignment.CenterHorizontally) {
        actions.forEach { (view, icon, label) ->
            IconButton(onClick = { model.activeView = view; model.sidebarVisible = true }) {
                Icon(icon, label, tint = if (model.activeView == view) colors.accent else colors.muted)
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        IconButton(onClick = { model.panelVisible = !model.panelVisible }) { Icon(Icons.Default.Build, "Toggle panel", tint = colors.muted) }
    }
}

@Composable
private fun EditorContent(model: IdeViewModel, modifier: Modifier) {
    val colors = LocalIdeColors.current
    Column(modifier.fillMaxHeight()) {
        EditorTabs(model)
        if (model.documents.isEmpty()) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(96.dp))
                Text("No file is open", color = colors.muted)
                Text("Choose a file in Explorer or use the command palette", color = colors.muted, fontSize = 12.sp)
                TextButton(onClick = { model.activeView = "explorer"; model.sidebarVisible = true }) { Text("Show Explorer") }
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                model.activeDocument?.let { document -> EditorPane(model, document, Modifier.weight(1f)) }
                model.splitDocument?.let { document -> EditorPane(model, document, Modifier.weight(1f), true) }
            }
        }
    }
}

@Composable
private fun BottomPanel(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    Column(Modifier.fillMaxSize().background(colors.panel)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf("terminal", "problems", "output").forEach { panel ->
                Text(panel.uppercase(), color = if (model.activePanel == panel) colors.accent else colors.muted, fontSize = 11.sp, modifier = Modifier.clickable { model.activePanel = panel }.padding(12.dp))
            }
            Text(if (model.problems.isEmpty()) "0 problems" else "${model.problems.size} problems", color = colors.muted, fontSize = 11.sp, modifier = Modifier.padding(8.dp))
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            IconButton(onClick = { model.panelVisible = false }, Modifier.size(30.dp)) { Icon(Icons.Default.Close, "Close panel", tint = colors.muted) }
        }
        when (model.activePanel) {
            "problems" -> LazyColumn(Modifier.fillMaxSize()) {
                if (model.problems.isEmpty()) item { Text("No compiler problems reported.", color = colors.muted, modifier = Modifier.padding(16.dp)) }
                items(model.problems) { problem ->
                    Column(Modifier.clickable {
                        val file = File(problem.file).let { if (it.isAbsolute) it else File(model.workspace, it.path) }
                        model.openFile(file, line = problem.line, column = problem.column)
                    }.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text("${problem.severity}: ${problem.message}", color = if (problem.severity == "warning") colors.warning else colors.error, fontSize = 12.sp)
                        Text("${problem.file}:${problem.line}:${problem.column}", color = colors.muted, fontSize = 11.sp)
                    }
                }
            }
            "output" -> Text(model.buildOutput.ifEmpty { "Build and Git output appears here." }, color = colors.foreground, fontSize = 12.sp, modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp))
            else -> TerminalPanel(model.terminals)
        }
    }
}

@Composable
private fun StatusBar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    val document = model.activeDocument
    val selection = document?.text?.selection
    val before = document?.text?.text?.substring(0, selection?.start?.coerceIn(0, document.text.text.length) ?: 0).orEmpty()
    val line = before.count { it == '\n' } + 1
    val column = before.length - before.lastIndexOf('\n')
    Row(Modifier.fillMaxWidth().height(25.dp).background(colors.accent).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(model.status, color = colors.background, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1)
        if (document != null) Text("${document.name.substringAfterLast('.').uppercase()}  Ln $line, Col $column  UTF-8", color = colors.background, fontSize = 11.sp)
    }
}

@Composable
private fun CommandPalette(model: IdeViewModel, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val actions = listOf(
        "File: Save" to { model.save() },
        "View: Toggle Split Editor" to model::split,
        "View: Toggle Panel" to { model.panelVisible = !model.panelVisible },
        "Terminal: Create New Terminal" to { model.terminals.create(); model.activePanel = "terminal"; model.panelVisible = true },
        "Preferences: Open Settings" to { model.activeView = "settings"; model.sidebarVisible = true },
        "Extensions: Refresh Packages" to { model.activeView = "packages"; model.packages.refresh() },
        "Build: Run Gradle Debug Build" to { model.runBuild("./gradlew assembleDebug") },
        "Git: Show Status" to { model.runGit(listOf("status", "--short")); model.activePanel = "output" },
        "LSP: Restart Language Server" to model::restartLsp,
        "LSP: Go to Definition" to model::goToDefinition,
    )
    Dialog(onDismissRequest = close) {
        val colors = LocalIdeColors.current
        var expanded by remember { mutableStateOf(false) }
        val scale by animateFloatAsState(if (expanded) 1f else 0.94f, motionSpec(), label = "palette-scale")
        LaunchedEffect(Unit) { expanded = true }
        Column(Modifier.fillMaxWidth().background(colors.sidebar).graphicsLayer { scaleX = scale; scaleY = scale; alpha = scale; shadowElevation = 24f }.padding(12.dp)) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Type a command") }, singleLine = true)
            LazyColumn(Modifier.height(320.dp)) {
                items(actions.filter { it.first.contains(query, true) }) { (name, action) ->
                    Text(name, color = colors.foreground, modifier = Modifier.fillMaxWidth().clickable { action(); close() }.padding(14.dp))
                }
            }
        }
    }
}
