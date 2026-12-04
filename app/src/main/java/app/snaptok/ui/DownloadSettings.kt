package app.snaptok.ui

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.download.MediaNaming
import app.snaptok.overlay.FloatingSaveSettings

internal fun LazyListScope.everydaySettingsItems(
    model: MainViewModel,
    settings: DownloadSettings,
    updating: Boolean,
    engine: String,
    chooseFolder: () -> Unit,
    systemNotifications: () -> Unit,
    openAdvanced: () -> Unit,
) {
    item("settings-heading") { SettingsHeading() }

    item("sec-capture") { SettingsSectionHeading("Capture & sharing") }
    item("floating-save") { FloatingSaveSettings(reduceMotion = settings.reduceMotion) }
    item("share-behaviour") {
        SettingCard("When sharing from another app") {
            ChoiceRow(
                title = "Share action",
                choices = listOf("instant" to "Instant background save", "sheet" to "Quick options sheet"),
                selected = settings.shareMode,
            ) { mode -> model.changeSettings { it.copy(shareMode = mode) } }
            SettingsDetail(
                if (settings.shareMode == "instant") "Shared links queue immediately using your saved defaults."
                else "Opens a compact Titanium options sheet before saving so you can pick quality or audio.",
            )
        }
    }

    item("sec-downloads") { SettingsSectionHeading("Downloads & quality") }
    item("save-location") {
        SaveLocationCard(
            options = settings.options,
            chooseFolder = chooseFolder,
            resetFolder = { model.resetFolder() },
            onSubfolderChange = { sub ->
                model.changeSettings { it.copy(options = it.options.copy(subfolderMode = sub)) }
            },
        )
    }
    item("default-quality") {
        DownloadQualityCard(settings.options.qualityHeight) { model.setDefaultQuality(it) }
    }
    item("photo-defaults") {
        SettingCard("Photo defaults") {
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
    }

    item("sec-notifications") { SettingsSectionHeading("Notifications") }
    item("notifications-card") {
        SettingCard("Download notifications") {
            SettingsToggle("Notify me", "Show download progress and alerts.", settings.notificationsEnabled) { enabled ->
                model.changeSettings { it.copy(notificationsEnabled = enabled) }
            }
            if (settings.notificationsEnabled) {
                TitaniumHairline()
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

    item("sec-appearance") { SettingsSectionHeading("Appearance") }
    item("appearance-card") {
        SettingCard("Titanium theme") {
            ChoiceRow(
                title = "Mode",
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
                    "Material You dynamic colour",
                    "Optional wallpaper accent tint on Android 12+. Turn off for pure Titanium Monochrome.",
                    settings.dynamicColor,
                ) { enabled -> model.changeSettings { it.copy(dynamicColor = enabled) } }
            }
            TitaniumHairline()
            SettingsToggle(
                "Reduce motion",
                "Use simpler transitions and static progress updates.",
                settings.reduceMotion,
            ) { enabled -> model.changeSettings { it.copy(reduceMotion = enabled) } }
            SettingsToggle(
                "Grid library",
                "Display saved media in two columns.",
                settings.grid,
            ) { enabled -> model.changeSettings { it.copy(grid = enabled) } }
        }
    }

    item("sec-updates") { SettingsSectionHeading("Updates & storage") }
    item("engine-card") { DownloadEngineCard(engine, updating, settings.reduceMotion) { model.updateEngine() } }
    if (BuildConfig.BUILD_TYPE == "preview") {
        item("app-updates") { AppUpdatesCard() }
    } else {
        item("app-version") {
            SettingCard("App updates") {
                SettingsDetail("Installed version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
                SettingsDetail("Download engine updates independently above so extractors stay fresh without waiting for a new APK.")
            }
        }
    }
    item("storage-card") { EverydayStorageSettings(model) }

    item("sec-advanced") { SettingsSectionHeading("Power users") }
    item("advanced-entry") {
        val semantics = LocalSnapTokSemanticColors.current
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp))
                .clickable(role = Role.Button, onClick = openAdvanced),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Advanced settings", style = MaterialTheme.typography.titleMedium)
                    SettingsDetail("Platform presets, parallel queue, playlists, MKV/audio formats, Cookies Vault, custom yt-dlp flags & battery reliability.")
                }
                Icon(SnapIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun SettingCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val semantics = LocalSnapTokSemanticColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp),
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
        title = "Download settings",
        description = "Everyday capture, quality, notifications, and Titanium appearance.",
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
        SettingsDetail("SnapTok prefers this quality or lower for new shares. It never upscales videos.")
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
            modifier = if (accessibilityLabel != null) {
                Modifier.semantics { contentDescription = "$accessibilityLabel, $selectedLabel" }
            } else Modifier,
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
internal fun DownloadEngineCard(version: String, updating: Boolean, reduceMotion: Boolean = false, update: () -> Unit) {
    SettingCard("Download engine") {
        Text(version, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        SettingsDetail("Updates yt-dlp site extractors independently so downloads stay reliable without waiting for an app update.")
        OutlinedButton(
            onClick = update,
            enabled = !updating,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.titaniumPressScale(enabled = !updating, reduceMotion = reduceMotion),
        ) {
            Text(if (updating) "Updating engine…" else "Update engine")
        }
        if (updating) SettingsDetail("Keep SnapTok open. The engine waits for any active download to finish.")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EverydayStorageSettings(model: MainViewModel) {
    val value by model.storage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.refreshStorage() }
    if (confirm) {
        ConfirmDialog(
            "Clear temporary files?",
            "Removes partial files belonging to finished or cancelled jobs. Active downloads and saved media are kept.",
            "Clear temporary files",
            { confirm = false },
        ) {
            confirm = false
            model.cleanCache()
        }
    }
    SettingCard("Storage") {
        value?.let {
            Text("Saved media · ${Formatter.formatFileSize(context, it.savedBytes)}", style = MaterialTheme.typography.bodyMedium)
            Text("Temporary files · ${Formatter.formatFileSize(context, it.temporaryBytes)}", style = MaterialTheme.typography.bodyMedium)
            SettingsDetail("Phone storage available · ${Formatter.formatFileSize(context, it.freeBytes)}")
        } ?: LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading storage summary"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
            OutlinedButton(onClick = { confirm = true }, shape = RoundedCornerShape(14.dp)) { Text("Clean up") }
            TextButton(onClick = { model.refreshStorage() }) { Text("Refresh") }
        }
    }
}
