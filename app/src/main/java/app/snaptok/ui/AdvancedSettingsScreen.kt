package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.BuildConfig
import app.snaptok.R
import app.snaptok.core.VideoQuality
import app.snaptok.data.*
import app.snaptok.download.MediaNaming
import app.snaptok.security.CustomArgsPolicy

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdvancedSettingsScreen(
    model: MainViewModel,
    settings: DownloadSettings,
    presets: Map<String, PlatformPreset>,
    editPlatform: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val cookieSummary by model.cookieSummary.collectAsStateWithLifecycle()
    var showCookieSheet by rememberSaveable { mutableStateOf(false) }
    var argsDraft by rememberSaveable(settings.options.customArgs) { mutableStateOf(settings.options.customArgs) }
    var argsError by remember { mutableStateOf<String?>(null) }

    if (showCookieSheet) {
        CookieVaultSheet(
            summary = cookieSummary,
            enabled = settings.options.useCookies,
            reduceMotion = settings.reduceMotion,
            onToggleEnabled = { enabled ->
                model.changeSettings { it.copy(options = it.options.copy(useCookies = enabled)) }
            },
            onImportUri = model::importCookiesFromUri,
            onImportText = model::importCookiesText,
            onClear = model::clearCookies,
            onError = model::notify,
            onDismiss = { showCookieSheet = false },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(SnapTokLayout.PagePadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item("adv-header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onBack,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    Icon(SnapIcons.ChevronLeft, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Settings")
                }
                PageHeading(
                    title = "Advanced settings",
                    description = "Power-user queue rules, formats, playlists, encrypted cookies, and custom yt-dlp flags.",
                )
            }
        }

        item("adv-sec-platforms") { SettingsSectionHeading("Per-platform overrides") }
        item("adv-platforms") {
            SettingCard("Defaults by platform") {
                SettingsDetail("Use a separate video quality or save folder for specific platforms.")
                DOWNLOAD_PLATFORMS.forEachIndexed { index, platform ->
                    if (index > 0) TitaniumHairline()
                    val preset = presets[platform]
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(platform, style = MaterialTheme.typography.titleSmall)
                            if (preset == null) {
                                SettingsDetail("Uses app defaults")
                            } else {
                                SettingsDetail("${VideoQuality.label(preset.qualityHeight)} · ${preset.destinationLabel}")
                            }
                        }
                        TextButton(
                            onClick = { editPlatform(platform) },
                            modifier = Modifier.semanticsLabel("Edit $platform defaults"),
                        ) { Text("Edit") }
                    }
                }
            }
        }

        item("adv-sec-queue") { SettingsSectionHeading("Queue & network rules") }
        item("adv-parallel") {
            SettingCard("Parallel downloads") {
                ChoiceRow(
                    title = "Simultaneous jobs",
                    choices = listOf("1" to "1 (Battery)", "2" to "2 (Balanced)", "3" to "3 (Fast)"),
                    selected = settings.parallelDownloads.toString(),
                ) { value ->
                    value.toIntOrNull()?.let { count ->
                        model.changeSettings { it.copy(parallelDownloads = count.coerceIn(1, 3)) }
                    }
                }
                SettingsDetail(
                    if (model.isLowRamDevice) "This device is low-RAM, so SnapTok keeps extraction at 1 concurrent job for reliability."
                    else "Runs up to ${settings.parallelDownloads} downloads concurrently while keeping media publication atomic.",
                )
                TitaniumHairline()
                SettingsToggle(
                    "Skip already-saved links",
                    "Prevent duplicate files when a link is already saved in your Library.",
                    settings.skipDuplicates,
                ) { enabled -> model.changeSettings { it.copy(skipDuplicates = enabled) } }
            }
        }

        item("adv-limits") {
            SettingCard("Download limits") {
                SettingsToggle("Unmetered connections only", "Wait for a network Android marks as unmetered.", settings.options.unmetered) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(unmetered = enabled)) }
                }
                SettingsToggle("Only while charging", "Queue downloads until the phone is charging.", settings.options.charging) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(charging = enabled)) }
                }
                TitaniumHairline()
                var expanded by remember { mutableStateOf(false) }
                Text("Maximum file size", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.semantics { contentDescription = "Maximum file size, ${settings.options.maxSizeMb} MB" },
                    ) {
                        Text("${settings.options.maxSizeMb} MB")
                        Spacer(Modifier.width(4.dp))
                        Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        DOWNLOAD_SIZE_LIMITS.forEach { mb ->
                            DropdownMenuItem(text = { Text("$mb MB") }, onClick = {
                                model.changeSettings { it.copy(options = it.options.copy(maxSizeMb = mb)) }
                                expanded = false
                            })
                        }
                    }
                }
                SettingsDetail("Applies to new downloads. Merging separate audio and video can use temporary staging space.")
            }
        }

        item("adv-sec-playlists") { SettingsSectionHeading("Playlists & open web") }
        item("adv-playlists") {
            SettingCard("Playlists & supported sites") {
                ChoiceRow(
                    title = "When a link contains a playlist",
                    choices = listOf("single" to "Single video", "ask" to "Ask & pick", "whole" to "Whole playlist"),
                    selected = settings.playlistMode,
                ) { mode -> model.changeSettings { it.copy(playlistMode = mode) } }
                ChoiceRow(
                    title = "Playlist safety cap",
                    choices = PLAYLIST_CAPS.map { it.toString() to "$it items" },
                    selected = settings.playlistCap.toString(),
                ) { cap ->
                    cap.toIntOrNull()?.let { count ->
                        model.changeSettings { it.copy(playlistCap = count) }
                    }
                }
                TitaniumHairline()
                SettingsToggle(
                    "Any public HTTPS media site (1,000+ sites)",
                    "Allow yt-dlp to extract public HTTPS links beyond the core social platforms. Private IPs and local hosts are always blocked.",
                    settings.allowAnyHttps,
                ) { enabled -> model.changeSettings { it.copy(allowAnyHttps = enabled) } }
            }
        }

        item("adv-sec-media") { SettingsSectionHeading("Formats, metadata & naming") }
        item("adv-containers") {
            SettingCard("Containers, audio & metadata") {
                ChoiceRow(
                    title = "Video container",
                    choices = listOf("mp4" to "MP4 (Universal)", "mkv" to "MKV (Matroska)"),
                    selected = settings.options.container,
                ) { container ->
                    model.changeSettings { it.copy(options = it.options.copy(container = container)) }
                }
                ChoiceRow(
                    title = "Audio-only format",
                    choices = listOf("m4a" to "M4A (AAC)", "original" to "Original stream"),
                    selected = settings.options.audioFormat,
                ) { format ->
                    model.changeSettings { it.copy(options = it.options.copy(audioFormat = format)) }
                }
                TitaniumHairline()
                SettingsToggle(
                    "Embed title & creator metadata",
                    "Writes title and uploader tags into saved media using lossless stream copy.",
                    settings.options.embedMetadata,
                ) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(embedMetadata = enabled)) }
                }
                SettingsToggle(
                    "Download English subtitles",
                    "Saves sidecar .srt or .vtt captions alongside the video when available.",
                    settings.options.downloadSubtitles,
                ) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(downloadSubtitles = enabled)) }
                }
                TitaniumHairline()
                var templateMenu by remember { mutableStateOf(false) }
                val currentTemplateLabel = MediaNaming.TEMPLATES.firstOrNull { it.first == settings.options.filenameTemplate }?.second
                    ?: "SnapTok ID (Default)"
                Text("Filename template", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(onClick = { templateMenu = true }, shape = RoundedCornerShape(14.dp)) {
                        Text(currentTemplateLabel)
                        Spacer(Modifier.width(4.dp))
                        Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(templateMenu, { templateMenu = false }) {
                        MediaNaming.TEMPLATES.forEach { (id, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                model.changeSettings { it.copy(options = it.options.copy(filenameTemplate = id)) }
                                templateMenu = false
                            })
                        }
                    }
                }
                SettingsDetail("Every template includes a short unique suffix so duplicate titles never collide.")
            }
        }

        item("adv-sec-power") { SettingsSectionHeading("Cookies Vault & yt-dlp flags") }
        item("adv-cookies") {
            val semantics = LocalSnapTokSemanticColors.current
            SettingCard("Encrypted Cookies Vault") {
                Text(
                    if (cookieSummary != null) {
                        "AES-256-GCM · ${cookieSummary!!.cookieCount} cookies across ${cookieSummary!!.domainCount} domains" +
                            if (settings.options.useCookies) " (Active)" else " (Paused)"
                    } else {
                        "No cookies stored"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (cookieSummary != null && settings.options.useCookies) semantics.success else MaterialTheme.colorScheme.onSurface,
                )
                SettingsDetail("Optional Netscape cookies.txt encrypted in Android Keystore for signed-in or age-gated public links.")
                OutlinedButton(
                    onClick = { showCookieSheet = true },
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(SnapIcons.Shield, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (cookieSummary != null) "Manage Cookies Vault" else "Set up Cookies Vault")
                }
            }
        }

        item("adv-custom-args") {
            SettingCard("Custom yt-dlp flags (guarded)") {
                SettingsDetail("Optional extra flags such as --sponsorblock-remove sponsor or --limit-rate 5M. Command execution, file paths, credential flags, and external downloaders are blocked.")
                OutlinedTextField(
                    value = argsDraft,
                    onValueChange = {
                        argsDraft = it.take(CustomArgsPolicy.MAX_LENGTH)
                        argsError = when (val check = CustomArgsPolicy.parse(argsDraft)) {
                            is CustomArgsPolicy.Result.Valid -> null
                            is CustomArgsPolicy.Result.Rejected -> check.reason
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Extra yt-dlp arguments") },
                    isError = argsError != null,
                    supportingText = argsError?.let { msg -> { Text(msg) } },
                    minLines = 1,
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val result = model.saveCustomArgs(argsDraft)
                            argsError = (result as? CustomArgsPolicy.Result.Rejected)?.reason
                        },
                        enabled = argsError == null && argsDraft.trim() != settings.options.customArgs,
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Save flags") }
                    if (settings.options.customArgs.isNotBlank() || argsDraft.isNotBlank()) {
                        TextButton(onClick = {
                            argsDraft = ""
                            argsError = null
                            model.saveCustomArgs("")
                        }) { Text("Clear") }
                    }
                }
            }
        }

        item("adv-sec-reliability") { SettingsSectionHeading("Reliability & legal") }
        item("adv-battery") {
            SettingCard("Background & battery reliability") {
                SettingsDetail("If Android pauses long background downloads or hides the floating Save button on Samsung, OnePlus/OPPO (ColorOS), or Xiaomi, allow unrestricted battery usage for SnapTok.")
                OutlinedButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        } catch (_: ActivityNotFoundException) {
                            model.notify("Open Android Settings → Apps → SnapTok → Battery.")
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Android battery settings") }
            }
        }

        item("adv-privacy") {
            SettingCard("Privacy & supported links") {
                Text(
                    "Supports public videos, photo posts, audio, and playlists from TikTok, YouTube, Instagram, X, Facebook, Reddit, Twitch, and 1,000+ public HTTPS media sites.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SettingsDetail("Downloads connect directly to their source from your phone. SnapTok has no accounts, no ads, and no analytics.")
                SettingsDetail(stringResource(R.string.download_use_notice))
                SettingsDetail("Licensed under GPL-3.0-only with LGPL-2.1 FFmpeg notices included in the app package.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/docs/android-terms.md") }
                            .onFailure { model.notify("Android could not open the usage and privacy notice.") }
                    }) { Text("Usage and privacy notice") }
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri("https://github.com/prabeshbhetwal/snaptok/blob/master/THIRD_PARTY_NOTICES.md") }
                            .onFailure { model.notify("Android could not open the open-source notices.") }
                    }) { Text("Open-source notices") }
                }
                SettingsDetail("SnapTok ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
            }
        }
    }
}
