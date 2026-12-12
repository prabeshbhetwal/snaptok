package app.snaptok.ui

import android.content.ClipboardManager
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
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
import app.snaptok.core.parseBatch
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.videoPlatform
import app.snaptok.data.*
import app.snaptok.security.PublicNetworkGuard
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
    layout: WindowLayoutInfo = WindowLayoutInfo(WindowWidthClass.Compact, false, 390.dp, 844.dp),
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
    val recentCompletedId by model.recentCompletedJobId.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    val url = remember(text, batch, settings.allowAnyHttps) {
        if (batch) null else saveLink(text, settings.allowAnyHttps)
    }
    val batchLinkCount = remember(text, batch, settings.allowAnyHttps) {
        if (!batch || text.isBlank()) 0
        else runCatching { parseBatch(text, allowAnyHttps = settings.allowAnyHttps, allowPlaylists = true).links.size }.getOrDefault(0)
    }
    val isPlaylist = url?.let(VideoLink::isPlaylistUrl) == true
    val photoLink = url?.takeIf(::canContainPhotoPost)
    val photoOnlyRoute = photoLink?.let(::usesPhotoPostRoute) == true
    val effectiveAudio = audio && !photoOnlyRoute
    val platform = url?.let(::videoPlatform)
    val preset = platform?.let { p -> presets[p] ?: presets["Other HTTPS"].takeIf { p !in DOWNLOAD_PLATFORMS } }
    val defaults = settings.options.withPlatformPreset(preset)
    val quality = qualityOverride ?: defaults.qualityHeight
    val photoOverride = photoDraft?.takeIf { it.url == photoLink && !effectiveAudio }?.options(defaults)
    val photos = photoOverride ?: defaults
    val folderLabel = saveDestination(batch, effectiveAudio, photoOnlyRoute, photos)
    val playlistSelectedActive = !batch && qualities?.isPlaylist == true && qualities?.items?.isNotEmpty() == true
    val ctaLabel = saveCtaLabel(
        busy = busy,
        audio = effectiveAudio,
        batch = batch,
        batchLinkCount = batchLinkCount,
        isPlaylist = playlistSelectedActive,
        selectedCount = selected.size,
        photoOnlyRoute = photoOnlyRoute,
    )
    val overrideBadges = activeSaveOverrideBadges(
        batch = batch,
        audio = audio,
        photoOnlyRoute = photoOnlyRoute,
        qualityOverride = qualityOverride,
        photoOverrideMode = photoOverride?.photoMode,
    )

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

    val activeJobs = remember(jobs) { jobs.filter(::activeDownload) }
    val liveJob = remember(activeJobs, jobs, recentCompletedId) {
        activeJobs.firstOrNull { it.status == JobStatus.DOWNLOADING && it.progress in 1..99 }
            ?: activeJobs.firstOrNull()
            ?: recentCompletedId?.let { id -> jobs.firstOrNull { it.id == id && it.status == JobStatus.SAVED } }
    }

    if (help) {
        AlertDialog(
            onDismissRequest = { help = false },
            title = { Text("How sharing works") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Share any link to SnapTok, paste directly on the Save tab, or turn on the Floating Save button in Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Works with TikTok, YouTube (videos & playlists), Instagram, X, Facebook, Reddit, Twitch, and 1,000+ public websites.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TitaniumHairline()
                    Text(
                        stringResource(R.string.download_use_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { help = false }) { Text("Done") } },
        )
    }

    val punycodeHost = url?.let(PublicNetworkGuard::isPunycodeUrl) == true
    val detectedStatus = when {
        batch && batchLinkCount > 0 -> "Batch mode · $batchLinkCount valid ${if (batchLinkCount == 1) "link" else "links"} ready"
        batch -> "Batch mode · Paste up to 50 links"
        playlistSelectedActive -> "${platformDisplayName(platform.orEmpty())} · ${selected.size} of ${qualities?.items?.size ?: 0} items selected"
        platform != null && isPlaylist -> "${platformDisplayName(platform)} · Playlist detected"
        platform != null && photoOnlyRoute -> "${platformDisplayName(platform)} · Photo post detected"
        platform != null && punycodeHost -> "${platformDisplayName(platform)} · International (Punycode) domain · Ready to save"
        platform != null -> "${platformDisplayName(platform)} · Ready to save"
        else -> null
    }
    val downloadEnabled = text.isNotBlank() && !busy && (batch || selected.isNotEmpty())
    val needsSelection = !batch && selected.isEmpty()
    val onPaste: () -> Unit = {
        val clip = runCatching { context.getSystemService(ClipboardManager::class.java)?.primaryClip }.getOrNull()
        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (pasted.isNullOrBlank()) model.notify("Copy a video link first") else change(pasted)
    }
    val onDownload: () -> Unit = {
        model.enqueueSelection(text, qualityOverride, selected, effectiveAudio, batch, photoOverride = photoOverride)
    }
    val onFolderClick: () -> Unit = { folder(platform.takeIf { preset != null }) }

    @Composable
    fun OptionsCardContent() {
        val semantics = LocalSnapTokSemanticColors.current
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .titaniumStaggerEnter(0, settings.reduceMotion)
                .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp)),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
                ) {
                    FilterChip(
                        selected = !batch,
                        onClick = { selectBatch(false) },
                        label = { Text("One link") },
                        enabled = !busy,
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            stateDescription = if (!batch) "Selected" else "Not selected"
                        },
                    )
                    FilterChip(
                        selected = batch,
                        onClick = { selectBatch(true) },
                        label = { Text("Batch links") },
                        enabled = !busy,
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            stateDescription = if (batch) "Selected" else "Not selected"
                        },
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = SnapTokLayout.TouchTarget)
                        .toggleable(
                            value = effectiveAudio,
                            enabled = !busy && !photoOnlyRoute,
                            role = Role.Switch,
                            onValueChange = { audio = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Audio only",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (photoOnlyRoute) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            when {
                                photoOnlyRoute -> "Unavailable for photo posts"
                                settings.options.audioFormat == "original" -> "Original quality"
                                else -> "M4A (Compatible)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = effectiveAudio,
                        onCheckedChange = null,
                        enabled = !busy && !photoOnlyRoute,
                    )
                }
                val qualityEnabled = !effectiveAudio && !busy && !(photoOnlyRoute && photos.photoMode == "images")
                val qualityButtonLabel = when {
                    photoOnlyRoute && photos.photoMode == "images" -> "Original photos"
                    batch && qualityOverride == null -> "Quality by platform"
                    else -> VideoQuality.label(quality)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    Box {
                        OutlinedButton(
                            onClick = { menu = true },
                            enabled = qualityEnabled,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.semantics {
                                contentDescription = "Video quality, $qualityButtonLabel"
                                stateDescription = if (menu) "Expanded" else "Collapsed"
                            },
                        ) {
                            Icon(SnapIcons.HighQuality, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(qualityButtonLabel)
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
                                },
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
                if (photoLink != null && !effectiveAudio) {
                    TitaniumHairline()
                    PhotoOptions(photos, PhotoOptionsScope.CurrentDownload, settings.reduceMotion) { value ->
                        val inheritsDefaults = value.photoMode == defaults.photoMode &&
                            value.slideSeconds == defaults.slideSeconds && value.slideMusic == defaults.slideMusic
                        photoDraft = if (inheritsDefaults) null else PhotoDraft(photoLink, value.photoMode, value.slideSeconds, value.slideMusic)
                    }
                } else if (photoLink != null && effectiveAudio) {
                    TitaniumHairline()
                    Text(
                        "Audio only skips photo carousels. Turn it off to choose Images or Slideshow.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    fun LazyListScope.activityColumnItems() {
        if (liveJob != null) item("fluid-capsule") {
            val isSaved = liveJob.status == JobStatus.SAVED
            val indeterminate = !isSaved && (
                liveJob.status == JobStatus.QUEUED ||
                    liveJob.status == JobStatus.RETRYING ||
                    (liveJob.status == JobStatus.DOWNLOADING && liveJob.progress <= 0)
                )
            val progressValue = when {
                isSaved -> 1f
                liveJob.status == JobStatus.SAVING -> 0.96f
                liveJob.status == JobStatus.DOWNLOADING && liveJob.progress in 1..99 -> liveJob.progress / 100f
                else -> null
            }
            val queueBadge = if (!isSaved && activeJobs.size > 1) "+${activeJobs.size - 1} queued" else null
            TitaniumFluidCapsule(
                title = liveJob.title,
                subtitle = capsuleSubtitle(liveJob),
                progress = progressValue,
                completed = isSaved,
                error = liveJob.status == JobStatus.FAILED,
                reduceMotion = settings.reduceMotion,
                indeterminate = indeterminate,
                queueBadge = queueBadge,
                trailing = {
                    TextButton(onClick = {
                        if (isSaved) {
                            model.dismissRecentCompletion()
                            model.openJob(liveJob.id)
                        } else {
                            showDownload(liveJob.id)
                        }
                    }) {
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
        } else if (settings.onboardingDone && jobs.isEmpty()) item("ready-tips") {
            SaveEmptyTipsCard(reduceMotion = settings.reduceMotion, onOpenSettings = openSettings)
        }

        item("recent-saves") {
            RecentSaves(jobs, library, model::openJob, showDownload, excludeId = liveJob?.id)
        }

        item("notification-permission") {
            NotificationPermissionCard(settings.notificationsEnabled, reduceMotion = settings.reduceMotion)
        }
    }

    val useTwoColumn = layout.isExpanded || (layout.useRail && layout.isCompactHeight)
    if (useTwoColumn) {
        val semantics = LocalSnapTokSemanticColors.current
        val bottomPad = if (layout.useRail) SnapTokLayout.BottomClearance else SnapTokLayout.PagePadding
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1.08f).fillMaxHeight(),
                state = listState,
                contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.SectionGap, bottom = bottomPad),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
            ) {
                item("save-input") {
                    SaveInputHeader(
                        text = text,
                        batch = batch,
                        busy = busy,
                        reduceMotion = settings.reduceMotion,
                        detectedStatus = detectedStatus,
                        optionsExpanded = optionsExpanded,
                        overrideBadges = overrideBadges,
                        onChange = ::change,
                        onPaste = onPaste,
                        toggleOptions = { optionsExpanded = !optionsExpanded; menu = false },
                        onHelp = { help = true },
                    )
                }
                if (optionsExpanded) item("download-options") { OptionsCardContent() }
                item("inline-action") {
                    SaveCommitSection(
                        folderLabel = folderLabel,
                        ctaLabel = ctaLabel,
                        busy = busy,
                        downloadEnabled = downloadEnabled,
                        needsSelection = needsSelection,
                        reduceMotion = settings.reduceMotion,
                        folder = onFolderClick,
                        download = onDownload,
                    )
                }
            }
            VerticalDivider(thickness = SnapTokLayout.CardBorder, color = semantics.hairline)
            LazyColumn(
                modifier = Modifier.weight(0.92f).fillMaxHeight(),
                contentPadding = PaddingValues(start = SnapTokLayout.PagePadding, end = SnapTokLayout.PagePadding, top = SnapTokLayout.SectionGap, bottom = bottomPad),
                verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
            ) {
                activityColumnItems()
            }
        }
        return
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        SaveForm(
            listState = listState,
            text = text,
            detectedStatus = detectedStatus,
            batch = batch,
            ctaLabel = ctaLabel,
            busy = busy,
            reduceMotion = settings.reduceMotion,
            folderLabel = folderLabel,
            optionsExpanded = optionsExpanded,
            overrideBadges = overrideBadges,
            onChange = ::change,
            onPaste = onPaste,
            toggleOptions = { optionsExpanded = !optionsExpanded; menu = false },
            onHelp = { help = true },
            folder = onFolderClick,
            downloadEnabled = downloadEnabled,
            download = onDownload,
            needsSelection = needsSelection,
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = if (layout.useRail) SnapTokLayout.MaxContentWidth else androidx.compose.ui.unit.Dp.Unspecified)
                .fillMaxWidth(),
        ) {
            if (optionsExpanded) item("download-options") { OptionsCardContent() }
            activityColumnItems()
        }
    }
}

@Composable
private fun SaveEmptyTipsCard(reduceMotion: Boolean, onOpenSettings: () -> Unit) {
    val semantics = LocalSnapTokSemanticColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Ready when you are", style = MaterialTheme.typography.titleMedium)
            Text(
                "Share links straight from TikTok, YouTube, Instagram, X, Reddit, or browsers — or turn on the 1-tap Floating Save button.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenSettings,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.titaniumPressScale(reduceMotion = reduceMotion),
            ) {
                Icon(SnapIcons.Tune, null, Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Floating Save & defaults")
            }
        }
    }
}

@Composable
internal fun RecentSaves(
    jobs: List<DownloadJob>,
    library: () -> Unit,
    play: (String) -> Unit,
    showDownload: (String) -> Unit,
    excludeId: String? = null,
) {
    val recent = jobs.asSequence()
        .filter { it.id != excludeId && ((it.status == JobStatus.SAVED && it.mediaUri != null) || activeDownload(it)) }
        .take(3).toList()
    if (recent.isEmpty()) return

    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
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
                val mediaState = rememberSavedMedia(if (ready) job.mediaUri else null)
                val media = mediaState.second
                val sizeBytes = media?.bytes
                val albumCount = remember(job.outputsJson) { job.outputs().count { it.mimeType.startsWith("image/") } }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                        .clickable(role = Role.Button, onClickLabel = if (ready) "Open saved media" else "View details") {
                            if (ready) play(job.id) else showDownload(job.id)
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val thumb = media?.thumbnail
                        if (thumb != null) {
                            Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(
                                when {
                                    albumCount > 0 -> SnapIcons.PhotoLibrary
                                    job.audioOnly -> SnapIcons.MusicNote
                                    else -> SnapIcons.VideoFile
                                },
                                null,
                                Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val imported = job.requestKey.startsWith("import:") || job.url == "snaptok:import"
                        val platformLabel = if (imported) "Imported" else platformDisplayName(videoPlatform(job.url))
                        val detailSuffix = when {
                            !ready -> capsuleSubtitle(job)
                            albumCount > 1 -> "$albumCount photos"
                            media != null && media.durationMs > 0L -> buildString {
                                append(formatDurationClock(media.durationMs / 1000L))
                                sizeBytes?.let { append(" · ${Formatter.formatFileSize(context, it)}") }
                            }
                            sizeBytes != null -> Formatter.formatFileSize(context, sizeBytes)
                            else -> "Saved"
                        }
                        Text(job.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "$platformLabel · $detailSuffix",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ready) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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

internal fun saveDestination(batch: Boolean, audio: Boolean, photoOnlyRoute: Boolean, options: DownloadOptions): String {
    if (batch) return "Platform folders from Settings"
    if (options.destinationTreeUri != null) return options.destinationLabel
    if (audio && !photoOnlyRoute) return "Music · Music/SnapTok"
    if (!photoOnlyRoute) return options.destinationLabel
    return when (options.photoMode) {
        "images" -> "Gallery · Pictures/SnapTok"
        "both" -> "Gallery · Pictures/SnapTok and Movies/SnapTok"
        else -> options.destinationLabel
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SaveInputHeader(
    text: String,
    batch: Boolean,
    busy: Boolean,
    reduceMotion: Boolean,
    detectedStatus: String?,
    optionsExpanded: Boolean,
    overrideBadges: List<String>,
    onChange: (String) -> Unit,
    onPaste: () -> Unit,
    toggleOptions: () -> Unit,
    onHelp: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f)) { PageHeading(title = "Save a post") }
            IconButton(onClick = onHelp) {
                Icon(SnapIcons.Info, "How sharing works", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SaveLinkField(text, onChange, batch, busy, detectedStatus)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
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
            if (!optionsExpanded && overrideBadges.isNotEmpty()) {
                overrideBadges.forEach { badge ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            badge,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveDestinationRow(folderLabel: String, folder: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SnapTokLayout.TouchTarget)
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
}

@Composable
private fun SaveCommitSection(
    folderLabel: String,
    ctaLabel: String,
    busy: Boolean,
    downloadEnabled: Boolean,
    needsSelection: Boolean,
    reduceMotion: Boolean,
    folder: () -> Unit,
    download: () -> Unit,
    modifier: Modifier = Modifier,
    showDestination: Boolean = true,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showDestination) SaveDestinationRow(folderLabel, folder)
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
            Text(ctaLabel)
        }
    }
}

@Composable
private fun SaveForm(
    listState: androidx.compose.foundation.lazy.LazyListState,
    text: String,
    detectedStatus: String?,
    batch: Boolean,
    ctaLabel: String,
    busy: Boolean,
    reduceMotion: Boolean,
    folderLabel: String,
    optionsExpanded: Boolean,
    overrideBadges: List<String>,
    onChange: (String) -> Unit,
    onPaste: () -> Unit,
    toggleOptions: () -> Unit,
    onHelp: () -> Unit,
    folder: () -> Unit,
    downloadEnabled: Boolean,
    download: () -> Unit,
    needsSelection: Boolean = false,
    modifier: Modifier = Modifier,
    extraContent: LazyListScope.() -> Unit,
) {
    val semantics = LocalSnapTokSemanticColors.current
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    Column(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(horizontal = SnapTokLayout.PagePadding, vertical = SnapTokLayout.SectionGap),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap),
        ) {
            item("save-input") {
                SaveInputHeader(
                    text = text,
                    batch = batch,
                    busy = busy,
                    reduceMotion = reduceMotion,
                    detectedStatus = detectedStatus,
                    optionsExpanded = optionsExpanded,
                    overrideBadges = overrideBadges,
                    onChange = onChange,
                    onPaste = onPaste,
                    toggleOptions = toggleOptions,
                    onHelp = onHelp,
                )
            }
            if (largeFont) {
                item("save-destination-inline") { SaveDestinationRow(folderLabel, folder) }
            }
            extraContent()
        }

        Column(Modifier.fillMaxWidth().background(semantics.dock)) {
            TitaniumHairline()
            SaveCommitSection(
                folderLabel = folderLabel,
                ctaLabel = ctaLabel,
                busy = busy,
                downloadEnabled = downloadEnabled,
                needsSelection = needsSelection,
                reduceMotion = reduceMotion,
                folder = folder,
                download = download,
                showDestination = !largeFont,
                modifier = Modifier.padding(horizontal = SnapTokLayout.PagePadding, vertical = 10.dp),
            )
        }
    }
}

@Composable
internal fun SaveLinkField(
    text: String,
    onChange: (String) -> Unit,
    batch: Boolean = false,
    readOnly: Boolean = false,
    supportingStatus: String? = null,
) {
    val semantics = LocalSnapTokSemanticColors.current
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        readOnly = readOnly,
        label = { Text(if (batch) "Paste up to 50 media links" else "Video or media link") },
        supportingText = supportingStatus?.let { status ->
            {
                Text(
                    status,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = semantics.success,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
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
                detectedStatus = "TikTok · Photo post detected",
                batch = false, ctaLabel = "Download post", busy = false, reduceMotion = false,
                folderLabel = "Gallery · Pictures/SnapTok", optionsExpanded = false,
                overrideBadges = listOf("Slideshow"),
                onChange = {}, onPaste = {}, toggleOptions = {}, onHelp = {}, folder = {}, downloadEnabled = true, download = {},
            ) { }
        }
    }
}
