package app.snaptok.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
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
    subpage: String?,
    setSubpage: (String?) -> Unit,
    notifications: () -> Unit,
    layout: WindowLayoutInfo = WindowLayoutInfo(WindowWidthClass.Compact, false, 390.dp, 844.dp),
) {
    val updating by model.updating.collectAsStateWithLifecycle()
    val engine by model.engineVersion.collectAsStateWithLifecycle()
    val engineStale by model.engineStale.collectAsStateWithLifecycle()
    val engineAgeDays by model.engineAgeDays.collectAsStateWithLifecycle()
    val caRootCount by model.caRootCount.collectAsStateWithLifecycle()
    val presets by model.platformPresets.collectAsStateWithLifecycle()
    var editingPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingFolderPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    // Save location opens first so the folder picker stays one tap away.
    var focusedGroup by rememberSaveable { mutableStateOf<String?>(SettingsFocus.LOCATION) }
    val everydayListState = rememberLazyListState()
    val bottomPadding = if (layout.useRail) SnapTokLayout.BottomClearance else SnapTokLayout.PagePadding + LocalFloatingNavBottomPadding.current
    val effectiveReduceMotion = settings.reduceMotion || LocalEffectiveReduceMotion.current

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

    if (layout.isExpanded) {
        val semantics = LocalSnapTokSemanticColors.current
        val activeCategory = when (subpage) {
            "advanced-cookies", "advanced-flags" -> "advanced"
            else -> subpage ?: "downloads"
        }
        val categories = listOf(
            Triple("downloads", "Downloads & storage", settings.options.destinationLabel),
            Triple("floating", "Floating Save", "Button size, visibility & 1-tap capture"),
            Triple("appearance", "Appearance & alerts", "Theme, motion & notifications"),
            Triple(
                "updates",
                if (engineStale) "Updates · Action" else "Updates",
                "App ${BuildConfig.VERSION_NAME} · $engine",
            ),
            Triple("advanced", "Advanced settings", "Per-site rules, queue, formats & cookies"),
            Triple("about", "About & privacy", "On-device only & open-source notices"),
        )
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .width(SnapTokLayout.SettingsRailWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item("rail-title") {
                    Box(Modifier.padding(bottom = 10.dp)) { SettingsHeading() }
                }
                categories.forEach { (id, label, subtitle) ->
                    item("cat-$id") {
                        val isSelected = activeCategory == id
                        val selection = selectionTokens(MaterialTheme.colorScheme)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(role = Role.Tab) { setSubpage(if (id == "downloads") null else id) }
                                .semantics { selected = isSelected },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) selection.selectedContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isSelected) selection.selectedContent else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSelected) selection.selectedContent.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            VerticalDivider(thickness = SnapTokLayout.CardBorder, color = semantics.hairline)
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = SnapTokLayout.ReadingWidth).fillMaxSize()) {
                    when (activeCategory) {
                        "floating" -> FloatingSaveSubpage(
                            reduceMotion = settings.reduceMotion,
                            onBack = { setSubpage(null) },
                            showBack = false,
                            bottomPadding = bottomPadding,
                        )
                        "appearance" -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
                            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
                        ) {
                            item("app-head") { PageHeading(title = "Appearance & alerts", description = "Theme, motion, and download notifications.") }
                            appearanceNotificationItems(model, settings, notifications)
                        }
                        "updates" -> UpdatesSubpage(
                            engine = engine,
                            updating = updating,
                            reduceMotion = settings.reduceMotion,
                            engineStale = engineStale,
                            engineAgeDays = engineAgeDays,
                            caRootCount = caRootCount,
                            updateEngine = { model.updateEngine() },
                            onBack = { setSubpage(null) },
                            showBack = false,
                            bottomPadding = bottomPadding,
                        )
                        "about" -> AboutPrivacySubpage(
                            onError = model::notify,
                            onBack = { setSubpage(null) },
                            showBack = false,
                            bottomPadding = bottomPadding,
                        )
                        "advanced" -> AdvancedSettingsScreen(
                            model = model,
                            settings = settings,
                            presets = presets,
                            editPlatform = { editingPlatform = it },
                            initialSheet = when (subpage) {
                                "advanced-cookies" -> "cookies"
                                "advanced-flags" -> "flags"
                                else -> null
                            },
                            onBack = { setSubpage(null) },
                            showBack = false,
                            bottomPadding = bottomPadding,
                        )
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            state = everydayListState,
                            contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
                            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
                        ) {
                            item("dl-head") { PageHeading(title = "Downloads & storage", description = "Folders, default quality, photo posts, and device storage.") }
                            downloadsAndStorageItems(model, settings, folder)
                        }
                    }
                }
            }
        }
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(
                targetState = subpage,
                transitionSpec = {
                    SnapTokMotion.pageTransition(
                        forward = targetState != null && initialState == null,
                        reduceMotion = effectiveReduceMotion,
                    )
                },
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = if (layout.useRail) SnapTokLayout.ReadingWidth else Dp.Unspecified)
                    .fillMaxWidth(),
                label = "SettingsSubscreen",
            ) { currentSubpage ->
                when (currentSubpage) {
                    "floating" -> FloatingSaveSubpage(
                        reduceMotion = settings.reduceMotion,
                        onBack = { setSubpage(null) },
                        bottomPadding = bottomPadding,
                    )
                    "updates" -> UpdatesSubpage(
                        engine = engine,
                        updating = updating,
                        reduceMotion = settings.reduceMotion,
                        engineStale = engineStale,
                        engineAgeDays = engineAgeDays,
                        caRootCount = caRootCount,
                        updateEngine = { model.updateEngine() },
                        onBack = { setSubpage(null) },
                        bottomPadding = bottomPadding,
                    )
                    "about" -> AboutPrivacySubpage(
                        onError = model::notify,
                        onBack = { setSubpage(null) },
                        bottomPadding = bottomPadding,
                    )
                    "advanced", "advanced-cookies", "advanced-flags" -> AdvancedSettingsScreen(
                        model = model,
                        settings = settings,
                        presets = presets,
                        editPlatform = { editingPlatform = it },
                        initialSheet = when (currentSubpage) {
                            "advanced-cookies" -> "cookies"
                            "advanced-flags" -> "flags"
                            else -> null
                        },
                        onBack = { setSubpage(null) },
                        bottomPadding = bottomPadding,
                    )
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = everydayListState,
                        contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
                        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
                    ) {
                        everydaySettingsItems(
                            model = model,
                            settings = settings,
                            engine = engine,
                            engineStale = engineStale,
                            engineAgeDays = engineAgeDays,
                            focused = focusedGroup,
                            focus = { focusedGroup = SettingsFocus.toggle(focusedGroup, it) },
                            chooseFolder = folder,
                            systemNotifications = notifications,
                            openFloatingSave = { setSubpage("floating") },
                            openUpdates = { setSubpage("updates") },
                            openAbout = { setSubpage("about") },
                            openAdvanced = { setSubpage("advanced") },
                        )
                    }
                }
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
    val displayPlatform = platformDisplayName(platform, forSettings = true)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("$displayPlatform defaults") },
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
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            choices.forEach { (value, label) ->
                val isSelected = selected == value
                FilterChip(
                    selected = isSelected,
                    onClick = { change(value) },
                    label = { Text(label) },
                    leadingIcon = if (isSelected) ({ SelectedChipIcon() }) else null,
                    colors = snapTokChipColors(),
                    border = snapTokChipBorder(isSelected),
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        stateDescription = if (isSelected) "Selected" else "Not selected"
                    },
                )
            }
        }
    }
}
