package app.snaptok.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.data.DownloadSettings
import app.snaptok.download.MediaNaming

/** Summary row that opens one focused group in place; the summary keeps the current value visible while closed. */
@Composable
internal fun ExpandableSettingsRow(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    reduceMotion: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = if (reduceMotion || LocalEffectiveReduceMotion.current) Modifier
    else Modifier.animateContentSize(tween(SnapTokMotion.ENTER_MS, easing = SnapTokMotion.AppleEase))
    Column(motion.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SnapTokLayout.TouchTarget)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse $title" else "Expand $title", onClick = onToggle)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                SnapIcons.ArrowDropDown,
                null,
                Modifier.size(22.dp).rotate(if (expanded) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SaveLocationSection(model: MainViewModel, settings: DownloadSettings, chooseFolder: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
        ChoiceRow(title = "Organise into subfolders", choices = MediaNaming.SUBFOLDERS, selected = settings.options.subfolderMode) { sub ->
            model.changeSettings { it.copy(options = it.options.copy(subfolderMode = sub)) }
        }
    }
}

@Composable
internal fun MediaDefaultsSection(model: MainViewModel, settings: DownloadSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Default video quality", style = MaterialTheme.typography.titleSmall)
        VideoQualityPicker(
            height = settings.options.qualityHeight,
            change = { model.setDefaultQuality(it) },
            accessibilityLabel = "Default video quality",
        )
        SettingsDetail("Prefers this quality or lower for new saves without upscaling.")
    }
    TitaniumHairline()
    PhotoOptions(settings.options, PhotoOptionsScope.Defaults, settings.reduceMotion) { value ->
        model.changeSettings { current ->
            current.copy(
                options = current.options.copy(photoMode = value.photoMode, slideSeconds = value.slideSeconds, slideMusic = value.slideMusic),
            )
        }
    }
}

@Composable
internal fun ShareModeSection(model: MainViewModel, settings: DownloadSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceRow(title = "When sharing from another app", choices = SHARE_MODE_CHOICES, selected = settings.shareMode) { mode ->
            model.changeSettings { it.copy(shareMode = mode) }
        }
        SettingsDetail(
            if (settings.shareMode == "instant") "Shared links queue right away using your defaults."
            else "Opens a compact options sheet so you can pick quality, photo mode, or audio first.",
        )
        ShareOptionsAliasToggle()
    }
}

@Composable
internal fun ThemeMotionSection(model: MainViewModel, settings: DownloadSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceRow(title = "Theme", choices = THEME_CHOICES, selected = settings.theme) { value ->
            model.changeSettings { it.copy(theme = value) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SettingsToggle(
                "Wallpaper colour tint",
                "Match your wallpaper colour on Android 12+. Turn off for pure monochrome.",
                settings.dynamicColor,
            ) { enabled -> model.changeSettings { it.copy(dynamicColor = enabled) } }
        }
        SettingsToggle("Reduce motion", "Use simpler transitions and static progress updates.", settings.reduceMotion) { enabled ->
            model.changeSettings { it.copy(reduceMotion = enabled) }
        }
    }
}

@Composable
internal fun NotificationsSection(model: MainViewModel, settings: DownloadSettings, systemNotifications: () -> Unit) {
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

/** Storage figures; refreshes when first shown so the summary row is current. */
@Composable
internal fun rememberStorageSummary(model: MainViewModel): String {
    val value by model.storage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { model.refreshStorage() }
    return storageSummary(value) { Formatter.formatFileSize(context, it) }
}

@Composable
internal fun StorageSection(model: MainViewModel, reduceMotion: Boolean = false) {
    val summary by model.storage.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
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
    val current = summary
    if (current == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Loading storage summary"))
        return
    }
    SettingsDetail("Temporary files are partial downloads. Saved media stays in your gallery or folder.")
    OutlinedButton(
        onClick = { confirm = true },
        enabled = current.temporaryBytes > 0L,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.titaniumPressScale(enabled = current.temporaryBytes > 0L, reduceMotion = reduceMotion),
    ) {
        Text(if (current.temporaryBytes > 0L) "Clean up temporary files" else "No temporary files to clean")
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
