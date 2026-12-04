package app.snaptok.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.PlatformPreset
import kotlinx.coroutines.flow.filter

@Composable
fun SettingsScreen(
    model: MainViewModel,
    settings: DownloadSettings,
    folder: () -> Unit,
    destinationPlatform: String?,
    platformPresented: () -> Unit,
    advancedOpen: Boolean,
    setAdvancedOpen: (Boolean) -> Unit,
    notifications: () -> Unit,
) {
    val updating by model.updating.collectAsStateWithLifecycle()
    val engine by model.engineVersion.collectAsStateWithLifecycle()
    val presets by model.platformPresets.collectAsStateWithLifecycle()
    var editingPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingFolderPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    val everydayListState = rememberLazyListState()

    LaunchedEffect(model) {
        model.scrollTopEvents.filter { it == 2 }.collect {
            everydayListState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(destinationPlatform) {
        if (destinationPlatform != null) {
            editingPlatform = destinationPlatform
            platformPresented()
        }
    }

    val platformFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val platform = pendingFolderPlatform
        pendingFolderPlatform = null
        if (platform != null && uri != null) model.setPlatformFolder(platform, uri)
    }

    AnimatedContent(
        targetState = advancedOpen,
        transitionSpec = {
            SnapTokMotion.pageTransition(
                forward = targetState,
                reduceMotion = settings.reduceMotion,
            )
        },
        label = "SettingsSubscreen",
    ) { showAdvanced ->
        if (showAdvanced) {
            AdvancedSettingsScreen(
                model = model,
                settings = settings,
                presets = presets,
                editPlatform = { editingPlatform = it },
                onBack = { setAdvancedOpen(false) },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = everydayListState,
                contentPadding = PaddingValues(SnapTokLayout.PagePadding),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
            ) {
                everydaySettingsItems(
                    model = model,
                    settings = settings,
                    updating = updating,
                    engine = engine,
                    chooseFolder = folder,
                    systemNotifications = notifications,
                    openAdvanced = { setAdvancedOpen(true) },
                )
            }
        }
    }

    editingPlatform?.let { platform ->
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
            dismiss = { editingPlatform = null },
        )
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
    dismiss: () -> Unit,
) {
    val treeUri = if (preset != null) preset.destinationTreeUri else options.destinationTreeUri
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("$platform defaults") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
            ) {
                SettingsDetail(if (preset == null) "Uses app defaults until you make a change." else "Changes apply immediately to new downloads.")
                Text("Video quality", style = MaterialTheme.typography.titleSmall)
                VideoQualityPicker(preset?.qualityHeight ?: options.qualityHeight, quality)
                Text("Save location", style = MaterialTheme.typography.titleSmall)
                Text(preset?.destinationLabel ?: options.destinationLabel)
                OutlinedButton(onClick = folder) { Text("Choose folder") }
                if (treeUri != null) TextButton(onClick = gallery) { Text("Use default gallery folder") }
                TitaniumHairline()
                TextButton(onClick = copyDefaults) { Text("Copy current app defaults") }
                if (preset != null) TextButton(onClick = followDefaults) { Text("Follow app defaults") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
    )
}

@Composable
fun SettingsToggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
            .toggleable(checked, onValueChange = change, role = Role.Switch),
        horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            SettingsDetail(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceRow(title: String, choices: List<String>, selected: String, change: (String) -> Unit) {
    ChoiceRow(
        title = title,
        choices = choices.map { it to it.replaceFirstChar { c -> c.uppercase() } },
        selected = selected,
        change = change,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@JvmName("ChoiceRowLabeled")
@Composable
fun ChoiceRow(title: String, choices: List<Pair<String, String>>, selected: String, change: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            choices.forEach { (value, label) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { change(value) },
                    label = { Text(label) },
                )
            }
        }
    }
}
