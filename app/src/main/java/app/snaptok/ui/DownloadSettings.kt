package app.snaptok.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
import app.snaptok.R
import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.download.MediaNaming
import app.snaptok.overlay.FloatingSaveSettings
import app.snaptok.overlay.FloatingSaveSummarySection

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.downloadsAndStorageItems(
    model: MainViewModel,
    settings: DownloadSettings,
    chooseFolder: () -> Unit,
) {
    item("downloads-group") {
        SettingsGroup {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Save location", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(settings.options.destinationLabel, style = MaterialTheme.typography.bodyLarge)
                SettingsDetail("New downloads use this folder. Some folders appear only in Files.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = chooseFolder,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                    ) { Text("Choose folder") }
                    if (settings.options.destinationTreeUri != null) {
                        TextButton(onClick = { model.resetFolder() }) { Text("Use default gallery folder") }
                    }
                }
                ChoiceRow(
                    title = "Organise into subfolders",
                    choices = MediaNaming.SUBFOLDERS,
                    selected = settings.options.subfolderMode,
                ) { sub ->
                    model.changeSettings { it.copy(options = it.options.copy(subfolderMode = sub)) }
                }
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Default video quality", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                VideoQualityPicker(
                    height = settings.options.qualityHeight,
                    change = { model.setDefaultQuality(it) },
                    accessibilityLabel = "Default video quality",
                )
                SettingsDetail("Prefers this quality or lower for new saves without upscaling.")
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Photo defaults", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                PhotoOptions(settings.options, PhotoOptionsScope.Defaults, settings.reduceMotion) { value ->
                    model.changeSettings { current ->
                        current.copy(
                            options = current.options.copy(
                                photoMode = value.photoMode,
                                slideSeconds = value.slideSeconds,
                                slideMusic = value.slideMusic,
                            )
                        )
                    }
                }
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceRow(
                    title = "When sharing from another app",
                    choices = listOf("instant" to "Instant background save", "sheet" to "Quick options sheet"),
                    selected = settings.shareMode,
                ) { mode -> model.changeSettings { it.copy(shareMode = mode) } }
                SettingsDetail(
                    if (settings.shareMode == "instant") "Shared links queue right away using your defaults."
                    else "Opens a compact options sheet so you can pick quality, photo mode, or audio first.",
                )
                ShareOptionsAliasToggle()
            }
        }
    }

    item("storage-group") {
        SettingsGroup {
            EverydayStorageSection(model, reduceMotion = settings.reduceMotion)
        }
    }
}

internal fun LazyListScope.appearanceNotificationItems(
    model: MainViewModel,
    settings: DownloadSettings,
    systemNotifications: () -> Unit,
) {
    item("appearance-group") {
        SettingsGroup {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceRow(
                    title = "Theme",
                    choices = listOf(
                        "system" to "System",
                        "dark" to "Dark",
                        "amoled" to "AMOLED",
                        "light" to "Light",
                    ),
                    selected = settings.theme,
                ) { value -> model.changeSettings { it.copy(theme = value) } }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsToggle(
                        "Wallpaper colour tint",
                        "Match your wallpaper colour on Android 12+. Turn off for pure monochrome.",
                        settings.dynamicColor,
                    ) { enabled -> model.changeSettings { it.copy(dynamicColor = enabled) } }
                }
                SettingsToggle(
                    "Reduce motion",
                    "Use simpler transitions and static progress updates.",
                    settings.reduceMotion,
                ) { enabled -> model.changeSettings { it.copy(reduceMotion = enabled) } }
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsToggle("Download notifications", "Show download progress and alerts.", settings.notificationsEnabled) { enabled ->
                    model.changeSettings { it.copy(notificationsEnabled = enabled) }
                }
                if (settings.notificationsEnabled) {
                    SettingsToggle("Progress bar", "Show the download percentage.", settings.showProgress) { enabled ->
                        model.changeSettings { it.copy(showProgress = enabled) }
                    }
                    SettingsToggle("Download completed", "Open saved downloads from their notifications.", settings.showCompletion) { enabled ->
                        model.changeSettings { it.copy(showCompletion = enabled) }
                    }
                    SettingsToggle("Download failed", "Tell me when a download needs attention.", settings.showErrors) { enabled ->
                        model.changeSettings { it.copy(showErrors = enabled) }
                    }
                }
                TextButton(onClick = systemNotifications) { Text("Android notification settings") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.everydaySettingsItems(
    model: MainViewModel,
    settings: DownloadSettings,
    engine: String,
    engineStale: Boolean = false,
    engineAgeDays: Long? = null,
    chooseFolder: () -> Unit,
    systemNotifications: () -> Unit,
    openFloatingSave: () -> Unit,
    openUpdates: () -> Unit,
    openAbout: () -> Unit,
    openAdvanced: () -> Unit,
) {
    item("settings-heading") { SettingsHeading() }

    item("sec-downloads") { SettingsSectionHeading("Downloads") }
    item("downloads-group") {
        SettingsGroup {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Save location", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(settings.options.destinationLabel, style = MaterialTheme.typography.bodyLarge)
                SettingsDetail("New downloads use this folder. Some folders appear only in Files.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = chooseFolder,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.titaniumPressScale(reduceMotion = settings.reduceMotion),
                    ) { Text("Choose folder") }
                    if (settings.options.destinationTreeUri != null) {
                        TextButton(onClick = { model.resetFolder() }) { Text("Use default gallery folder") }
                    }
                }
                ChoiceRow(
                    title = "Organise into subfolders",
                    choices = MediaNaming.SUBFOLDERS,
                    selected = settings.options.subfolderMode,
                ) { sub ->
                    model.changeSettings { it.copy(options = it.options.copy(subfolderMode = sub)) }
                }
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Default video quality", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                VideoQualityPicker(
                    height = settings.options.qualityHeight,
                    change = { model.setDefaultQuality(it) },
                    accessibilityLabel = "Default video quality",
                )
                SettingsDetail("Prefers this quality or lower for new saves without upscaling.")
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Photo defaults", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                PhotoOptions(settings.options, PhotoOptionsScope.Defaults, settings.reduceMotion) { value ->
                    model.changeSettings { current ->
                        current.copy(
                            options = current.options.copy(
                                photoMode = value.photoMode,
                                slideSeconds = value.slideSeconds,
                                slideMusic = value.slideMusic,
                            )
                        )
                    }
                }
            }

            TitaniumHairline()

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceRow(
                    title = "When sharing from another app",
                    choices = listOf("instant" to "Instant background save", "sheet" to "Quick options sheet"),
                    selected = settings.shareMode,
                ) { mode -> model.changeSettings { it.copy(shareMode = mode) } }
                SettingsDetail(
                    if (settings.shareMode == "instant") "Shared links queue right away using your defaults."
                    else "Opens a compact options sheet so you can pick quality, photo mode, or audio first.",
                )
                ShareOptionsAliasToggle()
            }
        }
    }

    item("sec-floating") { SettingsSectionHeading("Floating Save") }
    item("floating-group") {
        SettingsGroup {
            FloatingSaveSummarySection(onCustomise = openFloatingSave)
        }
    }

    item("sec-appearance") { SettingsSectionHeading("Appearance & notifications") }
    appearanceNotificationItems(model, settings, systemNotifications)

    item("sec-more") { SettingsSectionHeading("Updates, storage & more") }
    item("more-group") {
        SettingsGroup {
            SettingsNavRow(
                title = if (engineStale) "Updates · Engine update recommended" else "Updates",
                detail = buildString {
                    append("App ${BuildConfig.VERSION_NAME} · $engine")
                    if (engineStale && engineAgeDays != null) append(" (${engineAgeDays}d old)")
                },
                onClick = openUpdates,
            )
            TitaniumHairline()
            EverydayStorageSection(model, reduceMotion = settings.reduceMotion)
            TitaniumHairline()
            SettingsNavRow(
                title = "Advanced settings",
                detail = "Per-site defaults, queue limits, formats, cookies, and developer options",
                onClick = openAdvanced,
            )
            TitaniumHairline()
            SettingsNavRow(
                title = "About & privacy",
                detail = "On-device only · Usage notice and open-source licences",
                onClick = openAbout,
            )
        }
    }
}

/** Borderless Titanium L1 settings surface relying on 0.75dp internal hairlines rather than boxed walls. */
@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

@Composable
internal fun SettingsNavRow(title: String, detail: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SnapTokLayout.TouchTarget)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            SettingsDetail(detail)
        }
        Icon(SnapIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ShareOptionsAliasToggle() {
    val context = LocalContext.current
    val component = remember(context) { ComponentName(context, "app.snaptok.ui.ShareOptionsAlias") }
    var enabled by remember {
        mutableStateOf(
            runCatching {
                context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }.getOrDefault(false),
        )
    }
    SettingsToggle(
        title = "Separate “SnapTok (Options)” share target",
        detail = "Adds a second entry in Android’s Share menu that always opens Quick Options.",
        checked = enabled,
    ) { next ->
        val state = if (next) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (runCatching {
                context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }.isSuccess
        ) {
            enabled = next
        }
    }
}

@Composable
internal fun SettingsSubpageHeader(title: String, description: String? = null, onBack: () -> Unit, showBack: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showBack) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Icon(SnapIcons.ChevronLeft, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Settings")
            }
        }
        PageHeading(title = title, description = description)
    }
}

@Composable
internal fun FloatingSaveSubpage(
    reduceMotion: Boolean,
    onBack: () -> Unit,
    showBack: Boolean = true,
    bottomPadding: Dp = SnapTokLayout.PagePadding,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item("floating-header") {
            SettingsSubpageHeader(
                title = "Floating Save",
                description = "Customise the Floating Save button, gestures, and 1-tap capture.",
                onBack = onBack,
                showBack = showBack,
            )
        }
        item("floating-body") {
            SettingsGroup {
                FloatingSaveSettings(reduceMotion = reduceMotion)
            }
        }
    }
}

@Composable
internal fun UpdatesSubpage(
    engine: String,
    updating: Boolean,
    reduceMotion: Boolean,
    engineStale: Boolean = false,
    engineAgeDays: Long? = null,
    caRootCount: Int = 0,
    updateEngine: () -> Unit,
    onBack: () -> Unit,
    showBack: Boolean = true,
    bottomPadding: Dp = SnapTokLayout.PagePadding,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item("updates-header") {
            SettingsSubpageHeader(
                title = "Updates",
                description = "Keep SnapTok and its download engine up to date.",
                onBack = onBack,
                showBack = showBack,
            )
        }
        item("app-updates") {
            if (BuildConfig.BUILD_TYPE == "preview") {
                AppUpdatesCard(reduceMotion = reduceMotion)
            } else {
                SettingCard("App updates") {
                    SettingsDetail("Installed version ${BuildConfig.VERSION_NAME}")
                    SettingsDetail("The download engine below updates independently so site support stays fresh without waiting for a new app update.")
                }
            }
        }
        item("engine-updates") {
            DownloadEngineCard(
                version = engine,
                updating = updating,
                reduceMotion = reduceMotion,
                stale = engineStale,
                ageDays = engineAgeDays,
                caRootCount = caRootCount,
                update = updateEngine,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutPrivacySubpage(
    onError: (String) -> Unit,
    onBack: () -> Unit,
    showBack: Boolean = true,
    bottomPadding: Dp = SnapTokLayout.PagePadding,
) {
    val uriHandler = LocalUriHandler.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item("about-header") {
            SettingsSubpageHeader(
                title = "About & privacy",
                description = "SnapTok ${BuildConfig.VERSION_NAME}",
                onBack = onBack,
                showBack = showBack,
            )
        }
        item("about-body") {
            SettingCard("Private & on-device") {
                Text(
                    "Saves public videos, photo posts, audio, and playlists from TikTok, YouTube, Instagram, X, Facebook, Reddit, Twitch, and 1,000+ public websites.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SettingsDetail("Downloads connect directly from your phone. SnapTok has no accounts, no ads, and no analytics.")
                SettingsDetail(stringResource(R.string.download_use_notice))
                TitaniumHairline()
                SettingsDetail("Free, open-source software.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/docs/android-terms.md") }
                            .onFailure { onError("Android could not open the usage and privacy notice.") }
                    }) { Text("Usage and privacy notice") }
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/THIRD_PARTY_NOTICES.md") }
                            .onFailure { onError("Android could not open the open-source notices.") }
                    }) { Text("Open-source notices") }
                }
                SettingsDetail("Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            }
        }
    }
}

@Composable
fun SettingCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun SettingsHeading() {
    PageHeading(
        title = "Settings",
        description = "Downloads, floating capture, appearance, and updates.",
    )
}

@Composable
internal fun SettingsSectionHeading(title: String) {
    Text(
        title.uppercase(),
        Modifier.padding(top = 6.dp, start = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SaveLocationCard(
    options: DownloadOptions,
    chooseFolder: () -> Unit,
    resetFolder: () -> Unit,
    onSubfolderChange: (String) -> Unit = {},
) {
    SettingCard("Save location") {
        Text(options.destinationLabel, style = MaterialTheme.typography.bodyLarge)
        SettingsDetail("New downloads use this folder. Some folders appear only in Files.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = chooseFolder, shape = RoundedCornerShape(14.dp)) { Text("Choose folder") }
            if (options.destinationTreeUri != null) {
                TextButton(onClick = resetFolder) { Text("Use default gallery folder") }
            }
        }
        TitaniumHairline()
        ChoiceRow(
            title = "Organise into subfolders",
            choices = MediaNaming.SUBFOLDERS,
            selected = options.subfolderMode,
            change = onSubfolderChange,
        )
    }
}

@Composable
internal fun DownloadQualityCard(height: Int, change: (Int) -> Unit) {
    SettingCard("Default video quality") {
        VideoQualityPicker(height, change, accessibilityLabel = "Default video quality")
        SettingsDetail("Prefers this quality or lower for new saves without upscaling.")
    }
}

@Composable
internal fun VideoQualityPicker(
    height: Int,
    change: (Int) -> Unit,
    accessibilityLabel: String? = null,
    label: (Int) -> String = VideoQuality::label,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = label(height)
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.semantics {
                if (accessibilityLabel != null) contentDescription = "$accessibilityLabel, $selectedLabel"
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            },
        ) {
            Text(selectedLabel)
            Spacer(Modifier.width(4.dp))
            Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            VideoQuality.defaults.forEach { candidate ->
                DropdownMenuItem(text = { Text(label(candidate)) }, onClick = {
                    change(candidate)
                    expanded = false
                })
            }
        }
    }
}

@Composable
internal fun DownloadEngineCard(
    version: String,
    updating: Boolean,
    reduceMotion: Boolean = false,
    stale: Boolean = false,
    ageDays: Long? = null,
    caRootCount: Int = 0,
    update: () -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    SettingCard("Download engine") {
        Text(version, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        if (stale) {
            Text(
                buildString {
                    append("Update recommended")
                    if (ageDays != null) append(" · $ageDays days old")
                    append(" · Sites change often and newer extractors fix broken links.")
                },
                style = MaterialTheme.typography.bodySmall,
                color = semantics.warning,
            )
        } else if (ageDays != null) {
            Text(
                "Healthy · $ageDays ${if (ageDays == 1L) "day" else "days"} old" +
                    if (caRootCount > 0) " · Android CA store synced ($caRootCount roots)" else "",
                style = MaterialTheme.typography.bodySmall,
                color = semantics.success,
            )
        }
        SettingsDetail("Updates site support independently with SHA-256 verification so downloads stay reliable without waiting for an app update.")
        OutlinedButton(
            onClick = update,
            enabled = !updating,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.titaniumPressScale(enabled = !updating, reduceMotion = reduceMotion),
        ) {
            Text(if (updating) "Updating engine…" else if (stale) "Update engine now" else "Update engine")
        }
        if (updating) SettingsDetail("Keep SnapTok open. The engine waits for any active download to finish.")
    }
}

@Composable
private fun EverydayStorageSection(model: MainViewModel, reduceMotion: Boolean = false) {
    val value by model.storage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.refreshStorage() }
    if (confirm) {
        ConfirmDialog(
            "Clear temporary files?",
            "Removes partial files belonging to finished or cancelled downloads. Active downloads and saved media are kept.",
            "Clear temporary files",
            { confirm = false },
        ) {
            confirm = false
            model.cleanCache()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Storage", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        val summary = value
        if (summary != null) {
            SettingsDetail(
                "Saved media · ${Formatter.formatFileSize(context, summary.savedBytes)}   ·   " +
                    "Temporary · ${Formatter.formatFileSize(context, summary.temporaryBytes)}",
            )
            SettingsDetail("Phone storage available · ${Formatter.formatFileSize(context, summary.freeBytes)}")
            OutlinedButton(
                onClick = { confirm = true },
                enabled = summary.temporaryBytes > 0L,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.titaniumPressScale(enabled = summary.temporaryBytes > 0L, reduceMotion = reduceMotion),
            ) {
                Text(if (summary.temporaryBytes > 0L) "Clean up temporary files" else "No temporary files to clean")
            }
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading storage summary"))
        }
    }
}
