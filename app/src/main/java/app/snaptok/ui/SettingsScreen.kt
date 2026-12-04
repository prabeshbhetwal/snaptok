package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
import app.snaptok.core.VideoQuality
import app.snaptok.data.DOWNLOAD_PLATFORMS
import app.snaptok.data.DOWNLOAD_SIZE_LIMITS
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.PlatformPreset

@Composable
fun SettingsScreen(model: MainViewModel, settings: DownloadSettings, folder: () -> Unit,
                   destinationPlatform: String?, platformPresented: () -> Unit, notifications: () -> Unit) {
    val updating by model.updating.collectAsStateWithLifecycle()
    val engine by model.engineVersion.collectAsStateWithLifecycle()
    val presets by model.platformPresets.collectAsStateWithLifecycle()
    var editingPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingFolderPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(destinationPlatform) {
        if (destinationPlatform != null) {
            if (!BuildConfig.PUBLIC_PREVIEW) editingPlatform = destinationPlatform
            platformPresented()
        }
    }
    val platformFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val platform = pendingFolderPlatform
        pendingFolderPlatform = null
        if (platform != null && uri != null) model.setPlatformFolder(platform, uri)
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(SnapTokLayout.PagePadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)
    ) {
        settingsItems(model, settings, presets, updating, engine, folder, notifications) { editingPlatform = it }
    }
    editingPlatform?.takeUnless { BuildConfig.PUBLIC_PREVIEW }?.let { platform ->
        val preset = presets[platform]
        PlatformDefaultsDialog(
            platform = platform,
            options = settings.options,
            preset = preset,
            quality = { model.setPlatformQuality(platform, it) },
            folder = {
                if (pendingFolderPlatform == null) {
                    val selectedTree = if (preset != null) preset.destinationTreeUri else settings.options.destinationTreeUri
                    pendingFolderPlatform = platform
                    try {
                        platformFolder.launch(selectedTree?.toUri())
                    } catch (_: ActivityNotFoundException) {
                        pendingFolderPlatform = null
                        model.notify("Android could not open the folder picker.")
                    }
                }
            },
            gallery = { model.setPlatformFolder(platform, null) },
            copyDefaults = { model.savePlatform(platform, true) },
            followDefaults = { model.savePlatform(platform, false) },
            dismiss = { editingPlatform = null }
        )
    }
}

internal fun LazyListScope.advancedSettingsItems(
    model: MainViewModel,
    settings: DownloadSettings,
    presets: Map<String, PlatformPreset>,
    editPlatform: (String) -> Unit
) {
    if (!BuildConfig.PUBLIC_PREVIEW) {
        item { SettingsSectionHeading("More download settings") }
        item { PlatformDefaultsCard(presets, editPlatform) }
    }
    item {
        SettingCard(if (BuildConfig.PUBLIC_PREVIEW) "Import limits" else "Download limits") {
            if (!BuildConfig.PUBLIC_PREVIEW) {
                SettingsToggle("Unmetered connections only", "Wait for a network Android marks as unmetered.", settings.options.unmetered) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(unmetered = enabled)) }
                }
                SettingsToggle("Only while charging", "Queue downloads until the phone is charging.", settings.options.charging) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(charging = enabled)) }
                }
            }
            var expanded by remember { mutableStateOf(false) }
            val sizeTitle = if (BuildConfig.PUBLIC_PREVIEW) "Maximum selection size" else "Maximum file size"
            Text(sizeTitle, style = MaterialTheme.typography.titleSmall)
            Box {
                OutlinedButton(
                    onClick = { expanded = true },
                    modifier = Modifier.semantics { contentDescription = "$sizeTitle, ${settings.options.maxSizeMb} MB" }
                ) { Text("${settings.options.maxSizeMb} MB") }
                DropdownMenu(expanded, { expanded = false }) {
                    DOWNLOAD_SIZE_LIMITS.forEach { mb ->
                        DropdownMenuItem(text = { Text("$mb MB") }, onClick = {
                            model.changeSettings { it.copy(options = it.options.copy(maxSizeMb = mb)) }
                            expanded = false
                        })
                    }
                }
            }
            SettingsDetail(if (BuildConfig.PUBLIC_PREVIEW) "This limit applies to the combined size of files in one import."
                else "The limit applies to new downloads. Combining media can use extra temporary space.")
        }
    }
    item { SettingsSectionHeading("App preferences") }
    item { SettingCard("Appearance") {
        ChoiceRow("Theme", listOf("system", "light", "dark"), settings.theme) { value -> model.changeSettings { it.copy(theme = value) } }
        SettingsToggle("Reduce motion", "Use simpler transitions and static progress updates.", settings.reduceMotion) { enabled -> model.changeSettings { it.copy(reduceMotion = enabled) } }
        SettingsToggle("Grid library", "Display saved videos in two columns.", settings.grid) { enabled -> model.changeSettings { it.copy(grid = enabled) } }
    } }
    if (!BuildConfig.PUBLIC_PREVIEW) item { app.snaptok.overlay.FloatingSaveSettings() }
    item { StorageSettings(model) }
}

@Composable
internal fun PlatformDefaultsCard(presets: Map<String, PlatformPreset>, edit: (String) -> Unit) {
    SettingCard("Defaults by platform") {
        SettingsDetail("Use a different quality or folder for a platform's new downloads.")
        DOWNLOAD_PLATFORMS.forEach { platform ->
            val preset = presets[platform]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(platform, style = MaterialTheme.typography.titleSmall)
                    if (preset == null) {
                        SettingsDetail("Uses app defaults")
                    } else {
                        SettingsDetail(VideoQuality.label(preset.qualityHeight))
                        SettingsDetail(preset.destinationLabel)
                    }
                }
                TextButton(
                    onClick = { edit(platform) },
                    modifier = Modifier.semanticsLabel("Edit $platform defaults")
                ) { Text("Edit") }
            }
        }
    }
}

@Composable
private fun PlatformDefaultsDialog(
    platform: String,
    options: DownloadOptions,
    preset: PlatformPreset?,
    quality: (Int) -> Unit,
    folder: () -> Unit,
    gallery: () -> Unit,
    copyDefaults: () -> Unit,
    followDefaults: () -> Unit,
    dismiss: () -> Unit
) {
    val treeUri = if (preset != null) preset.destinationTreeUri else options.destinationTreeUri
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("$platform defaults") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)
            ) {
                SettingsDetail(if (preset == null) "Uses app defaults until you make a change." else "Changes apply immediately to new downloads.")
                Text("Video quality", style = MaterialTheme.typography.titleSmall)
                VideoQualityPicker(preset?.qualityHeight ?: options.qualityHeight, quality)
                Text("Save location", style = MaterialTheme.typography.titleSmall)
                Text(preset?.destinationLabel ?: options.destinationLabel)
                OutlinedButton(onClick = folder) { Text("Choose folder") }
                if (treeUri != null) TextButton(onClick = gallery) { Text("Use default gallery folder") }
                HorizontalDivider()
                TextButton(onClick = copyDefaults) { Text("Copy current app defaults") }
                if (preset != null) TextButton(onClick = followDefaults) { Text("Follow app defaults") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageSettings(model: MainViewModel) {
    val value by model.storage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.refreshStorage() }
    if (confirm) ConfirmDialog("Clear temporary files?", "Removes partial files belonging to finished or cancelled jobs. Active downloads and saved media are kept. A future retry may download those parts again.", "Clear temporary files", { confirm = false }) { confirm = false; model.cleanCache() }
    SettingCard("Storage") {
        value?.let {
            Text("Saved media · ${Formatter.formatFileSize(context, it.savedBytes)}")
            Text("Temporary files · ${Formatter.formatFileSize(context, it.temporaryBytes)}")
            Text("Phone storage available · ${Formatter.formatFileSize(context, it.freeBytes)}", style = MaterialTheme.typography.bodySmall)
        } ?: LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading storage summary"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) { OutlinedButton(onClick = { confirm = true }) { Text("Clean up") }; TextButton(onClick = { model.refreshStorage() }) { Text("Refresh") } }
        Text("Saved size includes accessible files still in your history. Use each video's menu to delete a saved file.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun SettingsToggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
            .toggleable(checked, onValueChange = change, role = Role.Switch),
        horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            SettingsDetail(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceRow(title: String, choices: List<String>, selected: String, change: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) { choices.forEach { value -> FilterChip(selected == value, { change(value) }, label = { Text(value.replaceFirstChar { it.uppercase() }) }) } }
}
