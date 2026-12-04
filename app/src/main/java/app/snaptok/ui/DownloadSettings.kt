package app.snaptok.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.snaptok.BuildConfig
import app.snaptok.R
import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.PlatformPreset
import app.snaptok.overlay.FloatingSaveSettings

internal fun LazyListScope.settingsItems(
    model: MainViewModel,
    settings: DownloadSettings,
    presets: Map<String, PlatformPreset>,
    updating: Boolean,
    engine: String,
    chooseFolder: () -> Unit,
    systemNotifications: () -> Unit,
    editPlatform: (String) -> Unit
) {
    item { SettingsHeading() }
    item { SaveLocationCard(settings.options, chooseFolder, resetFolder = { model.resetFolder() }) }
    if (!BuildConfig.PUBLIC_PREVIEW) {
        item { DownloadQualityCard(settings.options.qualityHeight) { model.setDefaultQuality(it) } }
        item {
            SettingCard("Download notifications") {
                SettingsToggle("Notify me", "Show download progress and alerts.", settings.notificationsEnabled) { enabled ->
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
        item {
            SettingCard("Photo defaults") {
                PhotoOptions(settings.options) { value ->
                    model.changeSettings { current ->
                        current.copy(options = current.options.copy(
                            photoMode = value.photoMode,
                            slideSeconds = value.slideSeconds,
                            slideMusic = value.slideMusic
                        ))
                    }
                }
            }
        }
    }
    if (BuildConfig.BUILD_TYPE == "preview" || !BuildConfig.PUBLIC_PREVIEW) item { SettingsSectionHeading("Updates") }
    if (BuildConfig.BUILD_TYPE == "preview") item { AppUpdatesCard() }
    if (BuildConfig.BUILD_TYPE == "personalPreview") item {
        SettingCard("Personal Preview") {
            SettingsDetail("Installed version ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
            SettingsDetail("Install a newer Personal Preview APK over this copy to keep your Library.")
        }
    }
    if (!BuildConfig.PUBLIC_PREVIEW) item { DownloadEngineCard(engine, updating) { model.updateEngine() } }
    if (BuildConfig.PUBLIC_PREVIEW) {
        item { FloatingSaveSettings(systemNotifications) }
        item {
            SettingCard("Photo defaults") {
                PhotoOptions(settings.options, PhotoOptionsScope.ImportDefaults) { value ->
                    model.changeSettings { current ->
                        current.copy(options = current.options.copy(photoMode = value.photoMode, slideSeconds = value.slideSeconds))
                    }
                }
                if (settings.options.photoMode != "images") {
                    Text("Maximum slideshow dimension", style = MaterialTheme.typography.titleSmall)
                    VideoQualityPicker(settings.options.qualityHeight, model::setDefaultQuality, accessibilityLabel = "Maximum slideshow dimension") { size ->
                        if (size == 0) "Automatic · up to 1080 px" else "$size px"
                    }
                    SettingsDetail("Caps the longer edge of new slideshows. Original files keep their dimensions.")
                }
            }
        }
    }
    advancedSettingsItems(model, settings, presets, editPlatform)
    item {
        val uriHandler = LocalUriHandler.current
        SettingCard(if (BuildConfig.PUBLIC_PREVIEW) "Privacy & usage" else "Privacy & supported links") {
            if (BuildConfig.PUBLIC_PREVIEW) {
                SettingsDetail(PublicPreviewPolicy.IMPORT_FROM_SOURCE)
                SettingsDetail("SnapTok copies the media you select. Preview update checks contact GitHub. SnapTok has no account, ads or analytics.")
            } else {
                Text("Public videos from TikTok, X, Instagram, YouTube, Facebook and Reddit, plus Twitch clips and recorded videos. Photo posts can produce slideshows on TikTok, X, Instagram and YouTube when the complete image sequence is available.")
                SettingsDetail("Private or login-required posts, Stories and live streams are unavailable. Instagram can limit public access.")
                SettingsDetail("Shared posts save the first video unless an X link selects a specific video. For posts with several videos, use Check video formats in Save to choose which to download.")
                SettingsDetail("Downloads connect to their source. SnapTok reads the clipboard after a Paste or floating Save tap. Update checks contact GitHub. SnapTok has no account, ads or analytics.")
            }
            SettingsDetail(stringResource(R.string.download_use_notice))
            SettingsDetail("Licensed under GPL-3.0-only with LGPL-2.1 FFmpeg notices included in the app package.")
            TextButton(onClick = {
                try {
                    uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/docs/android-terms.md")
                } catch (_: ActivityNotFoundException) {
                    model.notify("Android could not open the usage and privacy notice.")
                } catch (_: IllegalArgumentException) {
                    model.notify("Android could not open the usage and privacy notice.")
                }
            }) { Text("Usage and privacy notice") }
            TextButton(onClick = {
                try {
                    uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/THIRD_PARTY_NOTICES.md")
                } catch (_: ActivityNotFoundException) {
                    model.notify("Android could not open the open-source notices.")
                } catch (_: IllegalArgumentException) {
                    model.notify("Android could not open the open-source notices.")
                }
            }) { Text("Open-source notices") }
        }
    }
    if (BuildConfig.BUILD_TYPE != "preview") item { Text("SnapTok ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium) }
}

@Composable
fun SettingCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun SettingsHeading() {
    Text(if (BuildConfig.PUBLIC_PREVIEW) "Settings" else "Download settings", Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge)
}

@Composable
internal fun SettingsSectionHeading(title: String) {
    Text(
        title,
        Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
internal fun SettingsDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SaveLocationCard(options: DownloadOptions, chooseFolder: () -> Unit, resetFolder: () -> Unit) {
    SettingCard("Save location") {
        Text(options.destinationLabel, style = MaterialTheme.typography.bodyLarge)
        SettingsDetail(if (BuildConfig.PUBLIC_PREVIEW) "New imports use this folder. Some folders appear only in Files."
            else "New downloads use this folder. Some folders appear only in Files.")
        OutlinedButton(onClick = chooseFolder) { Text("Choose folder") }
        if (options.destinationTreeUri != null) {
            TextButton(onClick = resetFolder) { Text("Use default gallery folder") }
        }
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
    label: (Int) -> String = VideoQuality::label
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = label(height)
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = if (accessibilityLabel != null) Modifier.semantics { contentDescription = "$accessibilityLabel, $selectedLabel" } else Modifier
        ) { Text(selectedLabel) }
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
internal fun DownloadEngineCard(version: String, updating: Boolean, update: () -> Unit) {
    SettingCard("Download engine") {
        Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SettingsDetail("Updates support for downloading from video sites.")
        OutlinedButton(onClick = update, enabled = !updating) {
            Text(if (updating) "Updating engine…" else "Update engine")
        }
        if (updating) SettingsDetail("Keep SnapTok open. The engine waits for any current download to finish.")
    }
}
