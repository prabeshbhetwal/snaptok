package app.snaptok.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    initialSheet: String? = null,
    onBack: () -> Unit,
    showBack: Boolean = true,
    bottomPadding: Dp = SnapTokLayout.PagePadding,
) {
    val context = LocalContext.current
    val cookieSummary by model.cookieSummary.collectAsStateWithLifecycle()
    var showCookieSheet by rememberSaveable(initialSheet) { mutableStateOf(initialSheet == "cookies") }
    var showFlagsSheet by rememberSaveable(initialSheet) { mutableStateOf(initialSheet == "flags") }
    var platformsExpanded by rememberSaveable { mutableStateOf(false) }

    if (showCookieSheet) {
        CookieVaultSheet(
            summary = cookieSummary,
            hasStoredCookies = model.hasStoredCookies,
            enabled = settings.options.useCookies,
            reduceMotion = settings.reduceMotion,
            onToggleEnabled = { enabled ->
                model.changeSettings { it.copy(options = it.options.copy(useCookies = enabled)) }
            },
            onToggleDomain = model::setCookieDomainEnabled,
            onToggleGenericSites = model::setAllowGenericCookieSites,
            onImportUri = model::importCookiesFromUri,
            onImportText = model::importCookiesText,
            onClear = model::clearCookies,
            onError = model::notify,
            onDismiss = { showCookieSheet = false },
        )
    }

    if (showFlagsSheet) {
        CustomFlagsSheet(
            currentArgs = settings.options.customArgs,
            reduceMotion = settings.reduceMotion,
            onSave = model::saveCustomArgs,
            onDismiss = { showFlagsSheet = false },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.PagePadding, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
    ) {
        item("adv-header") {
            SettingsSubpageHeader(
                title = "Advanced settings",
                description = "Per-site defaults, queue limits, formats, and sign-in cookies.",
                onBack = onBack,
                showBack = showBack,
            )
        }

        item("adv-sec-platforms") { SettingsSectionHeading("Per-site overrides") }
        item("adv-platforms") {
            val customisedCount = presets.size
            val platformSummary = when {
                customisedCount == 0 -> "Using app defaults · Tap to customise a site"
                customisedCount == 1 -> "1 site customised (${platformDisplayName(presets.keys.first(), forSettings = true)})"
                else -> "$customisedCount sites customised"
            }
            SettingsGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = SnapTokLayout.TouchTarget)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { platformsExpanded = !platformsExpanded }
                        .semantics { stateDescription = if (platformsExpanded) "Expanded" else "Collapsed" }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Defaults by platform", style = MaterialTheme.typography.titleMedium)
                        SettingsDetail(platformSummary)
                    }
                    Icon(
                        SnapIcons.ArrowDropDown,
                        null,
                        Modifier.size(22.dp).rotate(if (platformsExpanded) 180f else 0f),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (platformsExpanded) {
                    DOWNLOAD_PLATFORMS.forEach { platform ->
                        TitaniumHairline()
                        val preset = presets[platform]
                        val display = platformDisplayName(platform, forSettings = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = SnapTokLayout.TouchTarget)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { editPlatform(platform) }
                                .semantics { contentDescription = "Edit $display defaults" }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(display, style = MaterialTheme.typography.titleSmall)
                                if (preset == null) {
                                    SettingsDetail("Uses app defaults")
                                } else {
                                    SettingsDetail("${VideoQuality.label(preset.qualityHeight)} · ${preset.destinationLabel}")
                                }
                            }
                            Text(
                                "Edit",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        item("adv-sec-queue") { SettingsSectionHeading("Queue & network") }
        item("adv-queue") {
            SettingsGroup {
                ChoiceRow(
                    title = "Parallel downloads",
                    choices = listOf("1" to "1 (Battery)", "2" to "2 (Balanced)", "3" to "3 (Fast)"),
                    selected = settings.parallelDownloads.toString(),
                ) { value ->
                    value.toIntOrNull()?.let { count ->
                        model.changeSettings { it.copy(parallelDownloads = count.coerceIn(1, 3)) }
                    }
                }
                SettingsDetail(
                    if (model.isLowRamDevice) "Kept at 1 download at a time on this device to keep things smooth."
                    else "Downloads up to ${settings.parallelDownloads} items at the same time.",
                )
                TitaniumHairline()
                SettingsToggle(
                    "Skip already-saved links",
                    "Avoid duplicate files when a link is already in your Library.",
                    settings.skipDuplicates,
                ) { enabled -> model.changeSettings { it.copy(skipDuplicates = enabled) } }
                TitaniumHairline()
                SettingsToggle("Wi-Fi only", "Wait for Wi-Fi or an unmetered connection.", settings.options.unmetered) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(unmetered = enabled)) }
                }
                SettingsToggle("Only while charging", "Wait until the phone is charging.", settings.options.charging) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(charging = enabled)) }
                }
                TitaniumHairline()
                var expanded by remember { mutableStateOf(false) }
                val limitLabel = formatSizeLimitMb(settings.options.maxSizeMb)
                Text("Maximum file size", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.semantics {
                            contentDescription = "Maximum file size"
                            stateDescription = limitLabel
                        },
                    ) {
                        Text(limitLabel)
                        Spacer(Modifier.width(4.dp))
                        Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        DOWNLOAD_SIZE_LIMITS.forEach { mb ->
                            CheckedMenuItem(formatSizeLimitMb(mb), checked = mb == settings.options.maxSizeMb) {
                                model.changeSettings { it.copy(options = it.options.copy(maxSizeMb = mb)) }
                                expanded = false
                            }
                        }
                    }
                }
                SettingsDetail("Applies to new downloads. A post with several photos or videos shares one limit. Large videos may temporarily use extra storage while saving.")
            }
        }

        item("adv-sec-playlists") { SettingsSectionHeading("Playlists & websites") }
        item("adv-playlists") {
            SettingsGroup {
                ChoiceRow(
                    title = "When a link contains a playlist",
                    choices = listOf("single" to "Single video", "ask" to "Ask & pick", "whole" to "Whole playlist"),
                    selected = settings.playlistMode,
                ) { mode -> model.changeSettings { it.copy(playlistMode = mode) } }
                ChoiceRow(
                    title = "Playlist limit",
                    choices = PLAYLIST_CAPS.map { it.toString() to "$it items" },
                    selected = settings.playlistCap.toString(),
                ) { cap ->
                    cap.toIntOrNull()?.let { count ->
                        model.changeSettings { it.copy(playlistCap = count) }
                    }
                }
                TitaniumHairline()
                SettingsToggle(
                    "Allow any public website",
                    "Support 1,000+ public websites beyond core social apps. Local and private addresses are always blocked.",
                    settings.allowAnyHttps,
                ) { enabled -> model.changeSettings { it.copy(allowAnyHttps = enabled) } }
            }
        }

        item("adv-sec-media") { SettingsSectionHeading("Formats, info & naming") }
        item("adv-containers") {
            SettingsGroup {
                ChoiceRow(
                    title = "Video format",
                    choices = listOf("auto" to "Best quality (MP4 or WebM)", "mp4" to "MP4 (Universal)", "mkv" to "MKV (Preserves tracks)"),
                    selected = settings.options.container,
                ) { container ->
                    model.changeSettings { it.copy(options = it.options.copy(container = container)) }
                }
                SettingsDetail("MP4 plays almost everywhere, but some sources offer their highest quality only as WebM.")
                ChoiceRow(
                    title = "Audio-only format",
                    choices = listOf("m4a" to "M4A (Compatible)", "original" to "Original quality"),
                    selected = settings.options.audioFormat,
                ) { format ->
                    model.changeSettings { it.copy(options = it.options.copy(audioFormat = format)) }
                }
                TitaniumHairline()
                SettingsToggle(
                    "Embed title & creator info",
                    "Saves the title and creator details inside the file without re-encoding.",
                    settings.options.embedMetadata,
                ) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(embedMetadata = enabled)) }
                }
                SettingsToggle(
                    "Download English subtitles",
                    "Saves subtitle files (.srt or .vtt) alongside the video when available.",
                    settings.options.downloadSubtitles,
                ) { enabled ->
                    model.changeSettings { it.copy(options = it.options.copy(downloadSubtitles = enabled)) }
                }
                TitaniumHairline()
                var templateMenu by remember { mutableStateOf(false) }
                val currentTemplateLabel = MediaNaming.TEMPLATES.firstOrNull { it.first == settings.options.filenameTemplate }?.second
                    ?: "Default (SnapTok ID)"
                Text("Filename template", style = MaterialTheme.typography.titleSmall)
                Box {
                    OutlinedButton(
                        onClick = { templateMenu = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.semantics {
                            contentDescription = "Filename template"
                            stateDescription = currentTemplateLabel
                        },
                    ) {
                        Text(currentTemplateLabel)
                        Spacer(Modifier.width(4.dp))
                        Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(templateMenu, { templateMenu = false }) {
                        MediaNaming.TEMPLATES.forEach { (id, label) ->
                            CheckedMenuItem(label, checked = id == settings.options.filenameTemplate) {
                                model.changeSettings { it.copy(options = it.options.copy(filenameTemplate = id)) }
                                templateMenu = false
                            }
                        }
                    }
                }
                SettingsDetail("Example · ${MediaNaming.previewExample(settings.options.filenameTemplate)}")
            }
        }

        item("adv-sec-developer") { SettingsSectionHeading("Sign-in & developer") }
        item("adv-developer") {
            val cookieStatus = if (cookieSummary != null) {
                buildString {
                    append("Encrypted · ${cookieSummary!!.cookieCount} cookies across ${cookieSummary!!.domainCount} sites")
                    append(if (settings.options.useCookies) " (Domain-scoped)" else " (Paused)")
                    if (cookieSummary!!.expiredCount > 0) append(" · ${cookieSummary!!.expiredCount} expired")
                    else if (cookieSummary!!.expiringSoonCount > 0) append(" · Expiring soon")
                }
            } else if (model.hasStoredCookies) {
                "Vault data is unreadable · Pause, clear or replace it"
            } else {
                "No cookies stored · Optional for age-restricted or member-only links"
            }
            val flagsStatus = CustomArgsPolicy.summarize(settings.options.customArgs)
            SettingsGroup {
                SettingsNavRow(
                    title = "Cookies Vault",
                    detail = cookieStatus,
                    onClick = { showCookieSheet = true },
                )
                TitaniumHairline()
                SettingsNavRow(
                    title = "Custom extractor flags",
                    detail = flagsStatus,
                    onClick = { showFlagsSheet = true },
                )
                TitaniumHairline()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Background & battery reliability", style = MaterialTheme.typography.titleSmall)
                    SettingsDetail("If Android pauses long downloads or hides the Floating Save button on Samsung, OnePlus/OPPO, or Xiaomi devices, allow unrestricted battery usage for SnapTok.")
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
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CustomFlagsSheet(
    currentArgs: String,
    reduceMotion: Boolean,
    onSave: (String) -> CustomArgsPolicy.Result,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(currentArgs) { mutableStateOf(currentArgs) }
    var error by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Extractor presets & flags", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            SettingsDetail(
                "Pick safe presets below or enter allowlisted yt-dlp flags. " +
                    "Proxies, TLS overrides, headers, file paths, and command execution are always blocked."
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Safe presets", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CustomArgsPolicy.PRESETS.forEach { preset ->
                        val active = CustomArgsPolicy.isPresetActive(draft, preset)
                        FilterChip(
                            selected = active,
                            onClick = {
                                draft = CustomArgsPolicy.togglePreset(draft, preset)
                                error = when (val check = CustomArgsPolicy.parse(draft)) {
                                    is CustomArgsPolicy.Result.Valid -> null
                                    is CustomArgsPolicy.Result.Rejected -> check.reason
                                }
                            },
                            label = { Text(preset.label) },
                            leadingIcon = if (active) ({ SelectedChipIcon() }) else null,
                            colors = snapTokChipColors(),
                            border = snapTokChipBorder(active),
                        )
                    }
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it.take(CustomArgsPolicy.MAX_LENGTH)
                    error = when (val check = CustomArgsPolicy.parse(draft)) {
                        is CustomArgsPolicy.Result.Valid -> null
                        is CustomArgsPolicy.Result.Rejected -> check.reason
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Allowlisted yt-dlp flags (optional)") },
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(16.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        when (val result = onSave(draft)) {
                            is CustomArgsPolicy.Result.Valid -> onDismiss()
                            is CustomArgsPolicy.Result.Rejected -> error = result.reason
                        }
                    },
                    enabled = error == null && draft.trim() != currentArgs,
                    modifier = Modifier.titaniumPressScale(enabled = error == null && draft.trim() != currentArgs, reduceMotion = reduceMotion),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Save flags") }
                if (currentArgs.isNotBlank() || draft.isNotBlank()) {
                    TextButton(onClick = {
                        draft = ""
                        error = null
                        onSave("")
                        onDismiss()
                    }) { Text("Clear") }
                }
            }
        }
    }
}
