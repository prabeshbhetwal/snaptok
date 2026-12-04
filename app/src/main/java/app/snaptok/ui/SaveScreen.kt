package app.snaptok.ui

import android.content.ClipboardManager
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.R
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.videoPlatform
import app.snaptok.data.*
import kotlinx.coroutines.flow.filter

@Composable
fun PageHeading(eyebrow: String? = null, title: String, description: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        eyebrow?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.SemiBold,
        )
        description?.let {
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private data class PhotoDraft(val url: String, val mode: String, val seconds: Int, val music: Boolean) {
    fun options(defaults: DownloadOptions) = defaults.copy(photoMode = mode, slideSeconds = seconds, slideMusic = music)
}

private val photoDraftSaver = listSaver<PhotoDraft?, Any>(
    save = { draft -> draft?.let { listOf(it.url, it.mode, it.seconds, it.music) }.orEmpty() },
    restore = { PhotoDraft(it[0] as String, it[1] as String, it[2] as Int, it[3] as Boolean) }
)

private val selectedVideosSaver = Saver<Set<Int>, IntArray>(
    save = { it.toIntArray() },
    restore = { it.toSet() }
)

private fun saveLink(text: String, allowAnyHttps: Boolean) =
    runCatching { VideoLink.parse(text, allowAnyHttps = allowAnyHttps, allowPlaylists = true).url }.getOrNull()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SaveScreen(
    model: MainViewModel,
    jobs: List<DownloadJob>,
    settings: DownloadSettings,
    folder: (String?) -> Unit,
    library: () -> Unit,
    openSettings: () -> Unit,
    showDownload: (String) -> Unit,
) {
    val text by model.input.collectAsStateWithLifecycle()
    var batch by rememberSaveable { mutableStateOf(false) }
    var audio by rememberSaveable { mutableStateOf(false) }
    var qualityOverride by rememberSaveable { mutableStateOf<Int?>(null) }
    var photoDraft by rememberSaveable(stateSaver = photoDraftSaver) { mutableStateOf<PhotoDraft?>(null) }
    var optionsExpanded by rememberSaveable { mutableStateOf(false) }
    var showOnboarding by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = selectedVideosSaver) { mutableStateOf(setOf(1)) }
    val busy by model.busy.collectAsStateWithLifecycle()
    val inspecting by model.inspecting.collectAsStateWithLifecycle()
    val qualities by model.qualities.collectAsStateWithLifecycle()
    val presets by model.platformPresets.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    val url = remember(text, batch, settings.allowAnyHttps) {
        if (batch) null else saveLink(text, settings.allowAnyHttps)
    }
    val isPlaylist = url?.let(VideoLink::isPlaylistUrl) == true
    val photoLink = url?.takeIf(::canContainPhotoPost)
    val photoOnlyRoute = photoLink?.let(::usesPhotoPostRoute) == true
    val platform = url?.let(::videoPlatform)
    val preset = platform?.let { p -> presets[p] ?: presets["Other HTTPS"].takeIf { p !in DOWNLOAD_PLATFORMS } }
    val defaults = settings.options.withPlatformPreset(preset)
    val quality = qualityOverride ?: defaults.qualityHeight
    val photoOverride = photoDraft?.takeIf { it.url == photoLink && !audio }?.options(defaults)
    val photos = photoOverride ?: defaults
    val folderLabel = saveDestination(batch, audio, photoOnlyRoute, photos)

    LaunchedEffect(model) {
        model.scrollTopEvents.filter { it == 0 }.collect {
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(model) {
        model.events.collect { event ->
            if (event is UiEvent.Accepted && model.input.value.isEmpty()) {
                selected = setOf(1)
                photoDraft = null
                qualityOverride = null
                model.invalidateQualities()
            }
        }
    }

    // Auto-expand options when playlist inspection returns items so the user can pick tracks seamlessly.
    LaunchedEffect(qualities) {
        val current = qualities
        if (current != null && current.isPlaylist && current.items.isNotEmpty()) {
            optionsExpanded = true
            selected = current.items.map { it.index }.toSet()
        }
    }

    if (showOnboarding) {
        OnboardingSheet(
            settings = settings,
            onThemeChange = { value -> model.changeSettings { it.copy(theme = value) } },
            onQualityChange = { model.setDefaultQuality(it) },
            onOpenSettings = openSettings,
            onComplete = {
                showOnboarding = false
                model.completeOnboarding()
            },
            onDismiss = { showOnboarding = false },
        )
    }

    fun change(value: String) {
        val next = value.take(if (batch) 100_000 else 16_384)
        if (batch || saveLink(next, settings.allowAnyHttps) != url) photoDraft = null
        model.input.value = next
        qualityOverride = null
        selected = setOf(1)
        model.invalidateQualities()
    }

    fun selectBatch(enabled: Boolean) {
        if (enabled == batch) return
        batch = enabled
        photoDraft = null
        change(text)
    }

    val liveJob = remember(jobs) {
        jobs.firstOrNull(::activeDownload)
            ?: jobs.firstOrNull { it.status == JobStatus.SAVED && System.currentTimeMillis() - it.createdAt < 120_000L }
    }

    SaveForm(
        listState = listState,
        text = text,
        detectedBadge = when {
            batch -> "Batch mode"
            platform != null && isPlaylist -> "$platform · Playlist"
            platform != null -> platform
            else -> null
        },
        batch = batch,
        audio = audio,
        busy = busy,
        reduceMotion = settings.reduceMotion,
        folderLabel = folderLabel,
        optionsExpanded = optionsExpanded,
        onChange = ::change,
        onPaste = {
            val clip = runCatching { context.getSystemService(ClipboardManager::class.java)?.primaryClip }.getOrNull()
            val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            if (pasted.isNullOrBlank()) model.notify("Copy a video link first") else change(pasted)
        },
        toggleOptions = { optionsExpanded = !optionsExpanded; menu = false },
        folder = { folder(platform.takeIf { preset != null }) },
        downloadEnabled = text.isNotBlank() && !busy && (batch || selected.isNotEmpty()),
        download = { model.enqueueSelection(text, qualityOverride, selected, audio, batch, photoOverride = photoOverride) },
        needsSelection = !batch && selected.isEmpty(),
    ) {
        if (optionsExpanded) item("download-options") {
            val semantics = LocalSnapTokSemanticColors.current
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp)),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        FilterChip(selected = !batch, onClick = { selectBatch(false) }, label = { Text("One link") }, enabled = !busy)
                        FilterChip(selected = batch, onClick = { selectBatch(true) }, label = { Text("Batch links") }, enabled = !busy)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Audio only", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (settings.options.audioFormat == "original") "Original audio stream" else "M4A (AAC) audio",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = audio, onCheckedChange = { audio = it }, enabled = !busy, modifier = Modifier.semanticsLabel("Audio only"))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        Box {
                            OutlinedButton(onClick = { menu = true }, enabled = !audio && !busy, shape = RoundedCornerShape(14.dp)) {
                                Icon(SnapIcons.HighQuality, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (batch && qualityOverride == null) "Quality by platform" else VideoQuality.label(quality))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (qualityOverride != null) DropdownMenuItem(text = { Text("Use default quality") }, onClick = {
                                    qualityOverride = null
                                    menu = false
                                })
                                val heights = qualities?.heights?.let { listOf(0) + it } ?: VideoQuality.defaults
                                heights.forEach { value ->
                                    DropdownMenuItem(text = { Text(VideoQuality.label(value)) }, onClick = { qualityOverride = value; menu = false })
                                }
                            }
                        }
                        if (!photoOnlyRoute) {
                            OutlinedButton(
                                onClick = { model.inspect(text) },
                                enabled = !batch && text.isNotBlank() && !busy && !inspecting,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text(
                                    when {
                                        inspecting -> "Checking…"
                                        isPlaylist -> "Inspect playlist"
                                        else -> "Check video formats"
                                    }
                                )
                            }
                        }
                    }
                    qualities?.takeUnless { batch }?.let { result ->
                        TitaniumHairline()
                        Text(result.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (result.items.size > 1) {
                            Text(
                                "${if (result.isPlaylist) "Playlist items" else "Choose videos"} · ${selected.size}/${result.items.size} selected",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                                TextButton(onClick = { selected = result.items.map { it.index }.toSet() }, enabled = !busy) { Text("Select all") }
                                TextButton(onClick = { selected = emptySet() }, enabled = !busy) { Text("Clear") }
                            }
                            result.items.forEach { item ->
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                                        .toggleable(item.index in selected, enabled = !busy, role = Role.Checkbox) {
                                            selected = if (it) selected + item.index else selected - item.index
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = item.index in selected, onCheckedChange = null, enabled = !busy)
                                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                                    Text("${item.index}. ${item.title}", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    if (photoLink != null && !audio) {
                        TitaniumHairline()
                        PhotoOptions(photos, PhotoOptionsScope.CurrentDownload, settings.reduceMotion) { value ->
                            val inheritsDefaults = value.photoMode == defaults.photoMode &&
                                value.slideSeconds == defaults.slideSeconds && value.slideMusic == defaults.slideMusic
                            photoDraft = if (inheritsDefaults) null else PhotoDraft(photoLink, value.photoMode, value.slideSeconds, value.slideMusic)
                        }
                    }
                }
            }
        }

        if (liveJob != null) item("fluid-capsule") {
            val isSaved = liveJob.status == JobStatus.SAVED
            val progressValue = when {
                isSaved -> 1f
                liveJob.status == JobStatus.SAVING -> 0.96f
                liveJob.status == JobStatus.DOWNLOADING && liveJob.progress in 1..99 -> liveJob.progress / 100f
                else -> 0.12f
            }
            TitaniumFluidCapsule(
                title = liveJob.title,
                subtitle = if (isSaved) "Saved" else downloadStage(liveJob),
                progress = progressValue,
                completed = isSaved,
                error = liveJob.status == JobStatus.FAILED,
                reduceMotion = settings.reduceMotion,
                trailing = {
                    TextButton(onClick = { if (isSaved) model.openJob(liveJob.id) else showDownload(liveJob.id) }) {
                        Text(if (isSaved) "Play" else "Details")
                    }
                },
            )
        }

        if (!settings.onboardingDone && jobs.isEmpty()) item("onboarding-banner") {
            OnboardingBanner(
                reduceMotion = settings.reduceMotion,
                onStart = { showOnboarding = true },
                onDismiss = { model.completeOnboarding() },
            )
        }

        item("recent-saves") {
            RecentSaves(jobs, library, model::openJob, showDownload)
        }

        item("sharing-guide") {
            Column {
                TextButton(onClick = { help = !help }) { Text(if (help) "Hide guide" else "How sharing works") }
                val instructions = "Share any link to SnapTok, paste directly above, or turn on the floating Titanium Save button in Settings.\n\n" +
                    "Works with TikTok, YouTube (videos & playlists), Instagram, X, Facebook, Reddit, Twitch, and 1,000+ public HTTPS media sites."
                if (settings.reduceMotion) {
                    if (help) Text(instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    AnimatedVisibility(help) {
                        Text(instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item("notification-permission") { NotificationPermissionCard(settings.notificationsEnabled) }
    }
}

@Composable
internal fun RecentSaves(
    jobs: List<DownloadJob>,
    library: () -> Unit,
    play: (String) -> Unit,
    showDownload: (String) -> Unit,
) {
    val recent = jobs.asSequence()
        .filter { (it.status == JobStatus.SAVED && it.mediaUri != null) || activeDownload(it) }
        .take(3).toList()
    if (recent.isEmpty()) return

    val semantics = LocalSnapTokSemanticColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, semantics.hairline, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Recent saves", modifier = Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = library) { Text("View Library") }
        }
        for (job in recent) {
            key(job.id) {
                TitaniumHairline(Modifier.padding(horizontal = 18.dp))
                val ready = job.status == JobStatus.SAVED
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                        .clickable(role = Role.Button, onClickLabel = if (ready) "Open saved media" else "View details") {
                            if (ready) play(job.id) else showDownload(job.id)
                        }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val imported = job.requestKey.startsWith("import:") || job.url == "snaptok:import"
                        Text(job.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${if (imported) "Imported media" else videoPlatform(job.url)} · ${downloadStage(job)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ready) semantics.success else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                    Icon(
                        if (ready) SnapIcons.PlayArrow else SnapIcons.ChevronRight,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun saveDestination(batch: Boolean, audio: Boolean, photoOnlyRoute: Boolean, options: DownloadOptions): String {
    if (batch) return "Platform folders from Settings"
    if (options.destinationTreeUri != null) return options.destinationLabel
    if (audio) return "Music · Music/SnapTok"
    if (!photoOnlyRoute) return options.destinationLabel
    return when (options.photoMode) {
        "images" -> "Gallery · Pictures/SnapTok"
        "both" -> "Gallery · Pictures/SnapTok and Movies/SnapTok"
        else -> options.destinationLabel
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaveForm(
    listState: androidx.compose.foundation.lazy.LazyListState,
    text: String,
    detectedBadge: String?,
    batch: Boolean,
    audio: Boolean,
    busy: Boolean,
    reduceMotion: Boolean,
    folderLabel: String,
    optionsExpanded: Boolean,
    onChange: (String) -> Unit,
    onPaste: () -> Unit,
    toggleOptions: () -> Unit,
    folder: () -> Unit,
    downloadEnabled: Boolean,
    download: () -> Unit,
    needsSelection: Boolean = false,
    extraContent: LazyListScope.() -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(horizontal = SnapTokLayout.PagePadding, vertical = SnapTokLayout.SectionGap),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
        ) {
            item("save-input") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PageHeading(title = "Save a post")
                        detectedBadge?.let { badge ->
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .border(1.dp, semantics.hairline, CircleShape)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(badge, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                    SettingsDetail(stringResource(R.string.download_use_notice))
                    SaveLinkField(text, onChange, batch, busy)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        PasteLinkButton(onPaste, enabled = !busy, reduceMotion = reduceMotion)
                        OutlinedButton(
                            onClick = toggleOptions,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .titaniumPressScale(reduceMotion = reduceMotion)
                                .semantics { stateDescription = if (optionsExpanded) "Expanded" else "Collapsed" },
                        ) {
                            Text("Options")
                            Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp).rotate(if (optionsExpanded) 180f else 0f))
                        }
                    }
                }
            }
            extraContent()
        }

        Column(Modifier.fillMaxWidth().background(semantics.dock)) {
            TitaniumHairline()
            Column(
                Modifier.padding(horizontal = SnapTokLayout.PagePadding, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClick = folder)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(SnapIcons.FolderOpen, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Save to", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(folderLabel, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                    Icon(SnapIcons.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (needsSelection) Text(
                    "Choose at least one video in Options.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(
                    onClick = download,
                    enabled = downloadEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .titaniumPressScale(enabled = downloadEnabled, reduceMotion = reduceMotion),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    else Icon(SnapIcons.Download, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(if (busy) "Adding to queue…" else if (audio) "Download audio" else "Download post")
                }
            }
        }
    }
}

@Composable
internal fun SaveLinkField(text: String, onChange: (String) -> Unit, batch: Boolean = false, readOnly: Boolean = false) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        readOnly = readOnly,
        label = { Text(if (batch) "Paste up to 50 media links" else "Video or media link") },
        trailingIcon = if (text.isNotEmpty() && !readOnly) {
            { IconButton(onClick = { onChange("") }) { Icon(SnapIcons.Close, "Clear link") } }
        } else null,
        minLines = if (batch) 3 else 1,
        maxLines = if (batch) 5 else 3,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = RoundedCornerShape(18.dp),
    )
}

@Composable
internal fun PasteLinkButton(onPaste: () -> Unit, enabled: Boolean = true, reduceMotion: Boolean = false) {
    FilledTonalButton(
        onClick = onPaste,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .titaniumPressScale(enabled = enabled, reduceMotion = reduceMotion)
            .semanticsLabel("Paste link"),
    ) {
        Icon(SnapIcons.ContentPaste, null, Modifier.size(18.dp))
        Spacer(Modifier.width(SnapTokLayout.ItemGap))
        Text("Paste link", Modifier.clearAndSetSemantics {})
    }
}

@Preview(name = "Save · light", widthDp = 360, heightDp = 640, showBackground = true)
@Preview(name = "Save · dark, larger text", widthDp = 360, heightDp = 640, fontScale = 1.8f, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun SaveFormPreview() {
    SnapTokTheme("dark") {
        Surface {
            SaveForm(
                listState = rememberLazyListState(),
                text = "https://www.tiktok.com/@example/photo/123456789",
                detectedBadge = "TikTok",
                batch = false, audio = false, busy = false, reduceMotion = false,
                folderLabel = "Gallery · Pictures/SnapTok", optionsExpanded = false,
                onChange = {}, onPaste = {}, toggleOptions = {}, folder = {}, downloadEnabled = true, download = {},
            ) {
                item { TextButton(onClick = {}) { Text("How sharing works") } }
            }
        }
    }
}
