package app.snaptok.ui

import android.content.ClipboardManager
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.snaptok.R
import app.snaptok.core.VideoLink
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.VideoQuality
import app.snaptok.core.videoPlatform
import app.snaptok.data.*

@Composable
fun PageHeading(eyebrow: String? = null, title: String, description: String? = null) {
    eyebrow?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
    description?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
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

private fun saveLink(text: String) = runCatching { VideoLink.parse(text).url }.getOrNull()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SaveScreen(
    model: MainViewModel,
    jobs: List<DownloadJob>,
    settings: DownloadSettings,
    folder: (String?) -> Unit,
    library: () -> Unit,
    showDownload: (String) -> Unit,
) {
    val text by model.input.collectAsStateWithLifecycle()
    var batch by rememberSaveable { mutableStateOf(false) }
    var audio by rememberSaveable { mutableStateOf(false) }
    var qualityOverride by rememberSaveable { mutableStateOf<Int?>(null) }
    var photoDraft by rememberSaveable(stateSaver = photoDraftSaver) { mutableStateOf<PhotoDraft?>(null) }
    var optionsExpanded by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = selectedVideosSaver) { mutableStateOf(setOf(1)) }
    val busy by model.busy.collectAsStateWithLifecycle()
    val inspecting by model.inspecting.collectAsStateWithLifecycle()
    val qualities by model.qualities.collectAsStateWithLifecycle()
    val presets by model.platformPresets.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val url = remember(text, batch) { if (batch) null else saveLink(text) }
    val photoLink = url?.takeIf(::canContainPhotoPost)
    val photoOnlyRoute = photoLink?.let(::usesPhotoPostRoute) == true
    val platform = url?.let(::videoPlatform)
    val preset = platform?.let(presets::get)
    val defaults = settings.options.withPlatformPreset(preset)
    val quality = qualityOverride ?: defaults.qualityHeight
    val photoOverride = photoDraft?.takeIf { it.url == photoLink && !audio }?.options(defaults)
    val photos = photoOverride ?: defaults
    val folderLabel = saveDestination(batch, audio, photoOnlyRoute, photos)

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
    fun change(value: String) {
        val next = value.take(if (batch) 100_000 else 16_384)
        if (batch || saveLink(next) != url) photoDraft = null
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

    SaveForm(
        text, batch, audio, busy, folderLabel, optionsExpanded,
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
        needsSelection = !batch && selected.isEmpty()
    ) {
        if (optionsExpanded) item("download-options") {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        FilterChip(selected = !batch, onClick = { selectBatch(false) }, label = { Text("One link") }, enabled = !busy)
                        FilterChip(selected = batch, onClick = { selectBatch(true) }, label = { Text("Batch links") }, enabled = !busy)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Audio only", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = audio, onCheckedChange = { audio = it }, enabled = !busy, modifier = Modifier.semanticsLabel("Audio only"))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        Box {
                            OutlinedButton(onClick = { menu = true }, enabled = !audio && !busy) {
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
                            OutlinedButton(onClick = { model.inspect(text) }, enabled = !batch && text.isNotBlank() && !busy && !inspecting) {
                                Text(if (inspecting) "Checking…" else "Check video formats")
                            }
                        }
                    }
                    qualities?.takeUnless { batch }?.let { result ->
                        Text(result.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        if (result.items.size > 1) {
                            Text("Choose videos · ${selected.size} selected", style = MaterialTheme.typography.labelLarge)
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
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = item.index in selected, onCheckedChange = null, enabled = !busy)
                                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                                    Text("${item.index}. ${item.title}", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    if (photoLink != null && !audio) {
                        HorizontalDivider()
                        PhotoOptions(photos, PhotoOptionsScope.CurrentDownload) { value ->
                            val inheritsDefaults = value.photoMode == defaults.photoMode &&
                                value.slideSeconds == defaults.slideSeconds && value.slideMusic == defaults.slideMusic
                            photoDraft = if (inheritsDefaults) null else PhotoDraft(photoLink, value.photoMode, value.slideSeconds, value.slideMusic)
                        }
                    }
                }
            }
        }
        item("recent-saves") {
            RecentSaves(jobs, library, model::openJob, showDownload)
        }
        item("sharing-guide") {
            Column {
                TextButton(onClick = { help = !help }) { Text(if (help) "Hide guide" else "How sharing works") }
                val instructions = "Share a link to SnapTok, or enable the floating Save button in Settings. Shared links use your saved defaults.\n\n" +
                    "Use a public TikTok or X post link. Instagram, YouTube, Facebook, Reddit and Twitch are in beta."
                if (settings.reduceMotion) {
                    if (help) Text(instructions, style = MaterialTheme.typography.bodyMedium)
                } else AnimatedVisibility(help) { Text(instructions, style = MaterialTheme.typography.bodyMedium) }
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

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Recent saves", modifier = Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = library) { Text("View Library") }
        }
        for (job in recent) {
            key(job.id) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                val ready = job.status == JobStatus.SAVED
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = SnapTokLayout.TouchTarget)
                        .clickable(role = Role.Button, onClickLabel = if (ready) "Open saved media" else "View details") {
                            if (ready) play(job.id) else showDownload(job.id)
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(job.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(downloadStage(job), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                    Icon(if (ready) SnapIcons.PlayArrow else SnapIcons.ArrowForward, null, Modifier.size(20.dp))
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
    text: String,
    batch: Boolean,
    audio: Boolean,
    busy: Boolean,
    folderLabel: String,
    optionsExpanded: Boolean,
    onChange: (String) -> Unit,
    onPaste: () -> Unit,
    toggleOptions: () -> Unit,
    folder: () -> Unit,
    downloadEnabled: Boolean,
    download: () -> Unit,
    needsSelection: Boolean = false,
    extraContent: LazyListScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = SnapTokLayout.PagePadding, vertical = SnapTokLayout.SectionGap),
            verticalArrangement = Arrangement.spacedBy(SnapTokLayout.SectionGap)
        ) {
            item("save-input") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PageHeading(title = "Save a post")
                    SettingsDetail(stringResource(R.string.download_use_notice))
                    SaveLinkField(text, onChange, batch, busy)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        PasteLinkButton(onPaste, enabled = !busy)
                        OutlinedButton(
                            onClick = toggleOptions,
                            modifier = Modifier.semantics { stateDescription = if (optionsExpanded) "Expanded" else "Collapsed" }
                        ) {
                            Text("Options")
                            Icon(SnapIcons.ArrowDropDown, null, Modifier.size(18.dp).rotate(if (optionsExpanded) 180f else 0f))
                        }
                    }
                }
            }
            extraContent()
        }

        Surface(Modifier.fillMaxWidth(), tonalElevation = 2.dp) {
            Column(Modifier.padding(horizontal = SnapTokLayout.PagePadding, vertical = SnapTokLayout.ItemGap)) {
                TextButton(onClick = folder, modifier = Modifier.fillMaxWidth()) {
                    Icon(SnapIcons.FolderOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                    Column(Modifier.weight(1f)) {
                        Text("Save to", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(folderLabel, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                    Icon(SnapIcons.ArrowForward, null, Modifier.size(18.dp))
                }
                if (needsSelection) Text(
                    "Choose at least one video in Options.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = download,
                    enabled = downloadEnabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(SnapIcons.Download, null)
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
        label = { Text(if (batch) "Paste up to 50 video links" else "Video link") },
        minLines = if (batch) 3 else 1,
        maxLines = if (batch) 5 else 3,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = RoundedCornerShape(18.dp),
    )
}

@Composable
internal fun PasteLinkButton(onPaste: () -> Unit, enabled: Boolean = true) {
    FilledTonalButton(onClick = onPaste, enabled = enabled, modifier = Modifier.semanticsLabel("Paste link")) {
        Icon(SnapIcons.ContentPaste, null, Modifier.size(18.dp))
        Spacer(Modifier.width(SnapTokLayout.ItemGap))
        Text("Paste link", Modifier.clearAndSetSemantics {})
    }
}

@Preview(name = "Save · light", widthDp = 360, heightDp = 640, showBackground = true)
@Preview(name = "Save · dark, larger text", widthDp = 360, heightDp = 640, fontScale = 1.8f, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun SaveFormPreview() {
    SnapTokTheme {
        Surface {
            SaveForm(
                text = "https://www.tiktok.com/@example/photo/123456789",
                batch = false, audio = false, busy = false,
                folderLabel = "Gallery · Pictures/SnapTok", optionsExpanded = false,
                onChange = {}, onPaste = {}, toggleOptions = {}, folder = {}, downloadEnabled = true, download = {}
            ) {
                item { TextButton(onClick = {}) { Text("How sharing works") } }
            }
        }
    }
}
