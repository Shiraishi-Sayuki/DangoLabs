package com.sayuki.dangolabs.ide.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sayuki.dangolabs.ide.IdeSettings
import com.sayuki.dangolabs.ide.IdeViewModel
import com.sayuki.dangolabs.ide.ui.parseColor
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PackagesSidebar(model: IdeViewModel) {
    val controller = model.packages
    var query by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf("available") }
    val colors = LocalIdeColors.current
    LaunchedEffect(Unit) { controller.refresh() }
    OutlinedTextField(query, { query = it; controller.refresh(it) }, Modifier.fillMaxWidth(), label = { Text("Search packages") }, singleLine = true, enabled = !controller.busy.value)
    Row {
        Text("AVAILABLE", color = if (selectedTab == "available") colors.accent else colors.muted, modifier = Modifier.clickable { selectedTab = "available" }.padding(12.dp))
        Text("INSTALLED", color = if (selectedTab == "installed") colors.accent else colors.muted, modifier = Modifier.clickable { selectedTab = "installed" }.padding(12.dp))
    }
    controller.message.value?.let { Text(it, color = colors.error, modifier = Modifier.padding(8.dp), fontSize = 12.sp) }
    if (controller.busy.value) {
        val event = controller.progress.value
        val label = when (event?.type) {
            "refresh" -> "Refreshing ${event.repository.orEmpty()}"
            "resolving" -> "Resolving ${event.packageName.orEmpty()}"
            "downloading" -> {
                val downloaded = event.downloaded ?: 0L
                val total = event.total ?: 0L
                val percent = if (total > 0) " (${downloaded * 100 / total}%)" else ""
                "Downloading ${event.packageName.orEmpty()}: $downloaded / $total bytes$percent"
            }
            "installing" -> "Installing ${event.packageName.orEmpty()}"
            "complete" -> "Installed ${event.packageName.orEmpty()}"
            else -> "Verifying repository and applying operation…"
        }
        Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.padding(8.dp)); Text(label, fontSize = 12.sp) }
    }
    if (selectedTab == "available") {
        LazyColumn {
            items(controller.available.value, key = { "${it.repository}:${it.name}:${it.version}" }) { item ->
                val installed = controller.installed.value.firstOrNull { it.name == item.name }
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    Text("${item.name} ${item.version}", color = colors.foreground)
                    Text(item.description, color = colors.muted, fontSize = 12.sp)
                    Text("${item.repository} · ${item.size} bytes · ${item.dependencies.size} dependencies", color = colors.muted, fontSize = 10.sp)
                    Button(onClick = { controller.install(item.name) }, enabled = !controller.busy.value) {
                        Text(if (installed == null) "Install" else "Reinstall / update")
                    }
                }
            }
        }
    } else {
        LazyColumn {
            item { Button(onClick = controller::upgrade, enabled = !controller.busy.value, modifier = Modifier.padding(8.dp)) { Text("Upgrade all") } }
            items(controller.installed.value, key = { it.name }) { item ->
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    Text("${item.name} ${item.version}", color = colors.foreground)
                    Text("${item.files.size} files · ${item.repository}", color = colors.muted, fontSize = 11.sp)
                    TextButton(onClick = { controller.remove(item.name) }, enabled = !controller.busy.value) { Text("Uninstall", color = colors.error) }
                }
            }
        }
    }
}

@Composable
fun SettingsSidebar(model: IdeViewModel) {
    val colors = LocalIdeColors.current
    var raw by remember(model.settings) { mutableStateOf(model.rawSettings()) }
    var themeMenu by remember { mutableStateOf(false) }
    var themeInput by remember { mutableStateOf("") }
    var accent by remember(model.settings.accent) { mutableStateOf(model.settings.accent.orEmpty()) }
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val fonts = File(context.filesDir, "fonts").apply { mkdirs() }
                    val destination = File(fonts, "custom-${uri.toString().hashCode().toUInt().toString(16)}.ttf")
                    context.contentResolver.openInputStream(uri)?.use { input -> destination.outputStream().use(input::copyTo) }
                        ?: throw IllegalArgumentException("Cannot read the selected font")
                    android.graphics.Typeface.createFromFile(destination)
                    withContext(Dispatchers.Main) { model.updateSettings(model.settings.copy(fontFamily = "Custom", customFontPath = destination.absolutePath)) }
                }.onFailure { model.error = it.message }
            }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Theme", color = colors.foreground)
        TextButton(onClick = { themeMenu = true }) { Text(model.settings.theme) }
        DropdownMenu(themeMenu, { themeMenu = false }) {
            listOf("Dark+", "Light+", "Monokai", "Solarized", "One Dark", "High Contrast", "Material You").forEach { theme ->
                DropdownMenuItem(text = { Text(theme) }, onClick = { model.updateSettings(model.settings.copy(theme = theme, importedColors = emptyMap(), importedSyntax = emptyMap())); themeMenu = false })
            }
        }
        OutlinedTextField(themeInput, { themeInput = it }, Modifier.fillMaxWidth(), label = { Text("Paste VS Code theme JSON") })
        TextButton(onClick = { model.importTheme(themeInput) }, enabled = themeInput.isNotBlank()) { Text("Import theme colors") }
        Text("Editor font", color = colors.foreground)
        Row {
            listOf("JetBrains Mono", "Fira Code").forEach { family ->
                Text(family, color = if (model.settings.fontFamily == family) colors.accent else colors.muted, modifier = Modifier.clickable { model.updateSettings(model.settings.copy(fontFamily = family)) }.padding(8.dp), fontSize = 12.sp)
            }
        }
        TextButton(onClick = { fontPicker.launch(arrayOf("font/*", "application/octet-stream")) }) { Text("Import custom TTF/OTF font") }
        Text("Font size: ${model.settings.fontSize.toInt()} sp", color = colors.foreground)
        Slider(model.settings.fontSize, { model.updateSettings(model.settings.copy(fontSize = it)) }, valueRange = 8f..28f)
        Text("UI density: ${String.format(java.util.Locale.ROOT, "%.2f", model.settings.density)}×", color = colors.foreground)
        Slider(model.settings.density, { model.updateSettings(model.settings.copy(density = it)) }, valueRange = 0.8f..1.4f)
        OutlinedTextField(accent, { accent = it }, Modifier.fillMaxWidth(), label = { Text("Accent #RRGGBB") }, singleLine = true)
        TextButton(onClick = {
            runCatching { parseColor(accent) }.onSuccess { model.updateSettings(model.settings.copy(accent = accent)) }.onFailure { model.error = it.message }
        }) { Text("Apply accent") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(model.settings.showMinimap, { model.updateSettings(model.settings.copy(showMinimap = it)) }); Text("Minimap")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(model.settings.reduceMotion, { model.updateSettings(model.settings.copy(reduceMotion = it)) }); Text("Reduce motion")
        }
        Text("Panel position", color = colors.foreground)
        Row {
            listOf("bottom", "right").forEach { position ->
                Text(position, color = if (model.settings.panelPosition == position) colors.accent else colors.muted, modifier = Modifier.clickable { model.updateSettings(model.settings.copy(panelPosition = position)) }.padding(12.dp))
            }
        }
        Text("Sidebar position", color = colors.foreground)
        Row {
            listOf("left", "right").forEach { position ->
                Text(position, color = if (model.settings.sidebarPosition == position) colors.accent else colors.muted, modifier = Modifier.clickable { model.updateSettings(model.settings.copy(sidebarPosition = position)) }.padding(12.dp))
            }
        }
        Text("Raw settings.json", color = colors.foreground)
        OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth(), minLines = 10)
        Button(onClick = { model.updateRawSettings(raw) }) { Text("Validate and apply settings") }
        Text("Keybindings are stored in the keybindings object. Hardware defaults follow VS Code: Ctrl+S, Ctrl+F, Ctrl+G, Ctrl+Z/Y, Ctrl+D, Alt+Shift+↑/↓ and Ctrl+Shift+P.", color = colors.muted, fontSize = 11.sp)
    }
}
