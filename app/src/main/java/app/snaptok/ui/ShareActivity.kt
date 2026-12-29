package app.snaptok.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.snaptok.SnapTokApplication
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.JobStatus
import app.snaptok.data.PlaylistStep
import app.snaptok.data.SaveOutcome
import app.snaptok.data.SaveResult
import app.snaptok.data.downloadRequestKey
import app.snaptok.data.linkSubmission
import app.snaptok.data.oneTapStep
import app.snaptok.data.storedKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One shared link waiting on this screen. */
internal class PendingShare(val text: String, val link: String?, val sheet: Boolean) {
    /** One identity per link, however it is shown. */
    val id = link ?: text
    /** Handed to the queue or to a playlist read, with no answer yet. */
    var submitting by mutableStateOf(false)
    /** A playlist read is running and can still be cancelled. */
    var reading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** Handed over before the app was closed, and nothing shows that it was added. */
    var unconfirmed by mutableStateOf(false)
    /** The key of a single submitted job, to ask the queue about it later. */
    var requestKey: String? = null
    var job: Job? = null
}

/** Keeps the waiting links, and the work already running for them, while the screen is recreated. */
internal class PendingShares : ViewModel() {
    // Newest last. The last entry is on screen; older ones wait until saved or dismissed.
    val entries = mutableStateListOf<PendingShare>()
    /** The screen showing the entries now. */
    var screen: ShareActivity? = null

    /** The screen is gone for good. Playlist reads stop; a single link handed over is still queued. */
    override fun onCleared() = entries.forEach { if (it.reading) it.job?.cancel() }
}

class ShareActivity : ComponentActivity() {
    private val shares by viewModels<PendingShares>()
    private val pending get() = shares.entries
    private val container get() = (application as SnapTokApplication).container

    internal val pendingShares: List<PendingShare> get() = pending

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shares.screen = this
        when {
            pending.isNotEmpty() -> Unit
            savedInstanceState?.containsKey(STATE_TEXTS) == true -> restore(savedInstanceState)
            else -> accept(intent)
        }

        setContent {
            val settings = remember { container.preferences.snapshot() }
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor) {
                val states = rememberSaveableStateHolder()
                pending.lastOrNull()?.let { entry ->
                    BackHandler { dismiss(entry) }
                    states.SaveableStateProvider(entry.id) {
                        key(entry) {
                            val link = entry.link
                            if (!entry.sheet || link == null) InstantCard(entry)
                            else QuickOptionsSheet(entry, link, remember { container.preferences.snapshot() })
                        }
                    }
                }
            }
        }
    }

    // A second share arrives here rather than being dropped (launchMode is singleTop).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        accept(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_TEXTS, ArrayList(pending.map { it.text }))
        outState.putStringArrayList(STATE_LINKS, ArrayList(pending.map { it.link.orEmpty() }))
        outState.putBooleanArray(STATE_SHEETS, pending.map { it.sheet }.toBooleanArray())
        outState.putBooleanArray(STATE_HANDED_OVER, pending.map { it.submitting || it.unconfirmed }.toBooleanArray())
        outState.putStringArrayList(STATE_KEYS, ArrayList(pending.map { it.requestKey.orEmpty() }))
        outState.putStringArrayList(STATE_ERRORS, ArrayList(pending.map { it.error.orEmpty() }))
    }

    override fun onDestroy() {
        if (shares.screen === this) shares.screen = null
        super.onDestroy()
    }

    /** Puts the entries back without submitting any of them again. */
    private fun restore(state: Bundle) {
        val texts = state.getStringArrayList(STATE_TEXTS).orEmpty()
        val links = state.getStringArrayList(STATE_LINKS).orEmpty()
        val keys = state.getStringArrayList(STATE_KEYS).orEmpty()
        val errors = state.getStringArrayList(STATE_ERRORS).orEmpty()
        val sheets = state.getBooleanArray(STATE_SHEETS)
        val handedOver = state.getBooleanArray(STATE_HANDED_OVER)
        texts.forEachIndexed { index, text ->
            val entry = PendingShare(text, links.getOrNull(index)?.ifEmpty { null }, sheets?.getOrNull(index) == true)
            entry.requestKey = keys.getOrNull(index)?.ifEmpty { null }
            entry.error = errors.getOrNull(index)?.ifEmpty { null }
            pending.add(entry)
            if (handedOver?.getOrNull(index) == true) confirm(entry)
        }
        if (pending.isEmpty()) finish()
    }

    /**
     * The answer was lost with the old process. A stored job alone proves nothing: it is stored before it
     * is scheduled, and it may be an older one that failed or whose file is gone. Unless it is running or its
     * files are there, the user decides.
     */
    private fun confirm(entry: PendingShare) {
        entry.submitting = true
        entry.error = null
        val shares = shares
        val dao = container.dao
        val queue = container.queue
        shares.viewModelScope.launch {
            val job = entry.requestKey?.let { dao.findRequest(dao.storedKey(it)) }
            if (job != null && (job.status in RUNNING || job.status == JobStatus.SAVED && queue.filesAvailable(job))) {
                shares.screen?.saved(entry, "Already in your Library")
            } else {
                entry.submitting = false
                entry.unconfirmed = true
                entry.error = UNCONFIRMED
            }
        }
    }

    private fun parsedUrl(text: String): String? = if (text.isBlank()) null else runCatching {
        VideoLink.parse(text, allowAnyHttps = container.preferences.snapshot().allowAnyHttps, allowPlaylists = true).url
    }.getOrNull()

    private fun accept(intent: Intent) {
        val settings = container.preferences.snapshot()
        val mimeType = intent.type?.substringBefore(';')?.trim()?.lowercase()
        val text = if (intent.action == Intent.ACTION_SEND && mimeType == "text/plain") {
            intent.sharedPostText()
        } else {
            ""
        }
        val forceOptionsSheet = intent.component?.className?.endsWith("ShareOptionsAlias") == true ||
            intent.getBooleanExtra(EXTRA_OPTIONS, false)
        val link = parsedUrl(text)
        // A shared playlist is never expanded without the sheet showing the choice and the limit.
        val sheet = link != null && (settings.shareMode == "sheet" || forceOptionsSheet ||
            oneTapStep(link, settings.playlistMode) != PlaylistStep.SINGLE)
        add(PendingShare(text, link, sheet))
    }

    /** Puts [entry] on screen. A link already waiting comes forward instead of being submitted twice. */
    private fun add(entry: PendingShare) {
        val waiting = pending.firstOrNull { it.id == entry.id }
        if (waiting != null) pending.remove(waiting)
        if (waiting != null && waiting.error == null) {
            pending.add(waiting)
        } else {
            pending.add(entry)
            if (!entry.sheet) submitInstant(entry)
        }
    }

    private fun singleKey(link: String, options: DownloadOptions): String? =
        if (container.preferences.snapshot().skipDuplicates) downloadRequestKey(link, options) else null

    private fun submitInstant(entry: PendingShare) {
        val key = entry.link?.let { singleKey(it, container.preferences.optionsFor(it)) }
        val submission = container.linkSubmission()
        handOver(entry, key, playlist = false) { submission.submit(entry.text) }
    }

    internal fun saveFromSheet(entry: PendingShare, chosen: DownloadOptions, wholePlaylist: Boolean) {
        val link = entry.link ?: return
        if (entry.submitting) return
        val submission = container.linkSubmission()
        handOver(entry, if (wholePlaylist) null else singleKey(link, chosen), wholePlaylist) {
            if (wholePlaylist) submission.savePlaylist(link, chosen) else submission.save(link, chosen)
        }
    }

    /** Saves on the app scope, so closing or recreating this screen cannot drop a single link. */
    private fun handOver(entry: PendingShare, requestKey: String?, playlist: Boolean, save: suspend () -> SaveResult) {
        entry.submitting = true
        entry.reading = playlist
        entry.unconfirmed = false
        entry.error = null
        entry.requestKey = requestKey
        val shares = shares
        val app = applicationContext
        entry.job = container.scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            val result = save()
            entry.submitting = false
            entry.reading = false
            // The screen may have been recreated since, so the one showing the entry now gets the answer.
            val screen = shares.screen
            if (screen != null) screen.answer(entry, result)
            else if (!result.failed) Toast.makeText(app, result.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun answer(entry: PendingShare, result: SaveResult) {
        val index = pending.indexOf(entry)
        when {
            result.outcome == SaveOutcome.NEEDS_ACTION && !entry.sheet && index >= 0 ->
                pending[index] = PendingShare(entry.text, entry.link, sheet = true)
            result.failed -> entry.error = result.message
            else -> saved(entry, result.message)
        }
    }

    private fun saved(entry: PendingShare, message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        done(entry)
    }

    /** Back, Cancel and a tap outside. A playlist read stops; a single link handed over is still saved. */
    private fun dismiss(entry: PendingShare) {
        entry.job?.cancel()
        done(entry)
    }

    /** Closes the screen only when nothing else is waiting on it. */
    private fun done(entry: PendingShare) {
        if (entry !in pending) return
        if (pending.size > 1) pending.remove(entry) else finish()
    }

    @Composable
    private fun InstantCard(entry: PendingShare) {
        val semantics = LocalSnapTokSemanticColors.current
        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("SnapTok", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    Text(
                        entry.error ?: "Adding to your download queue…",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (entry.error != null) {
                        if (entry.unconfirmed) TextButton(onClick = { submitInstant(entry) }) { Text("Try again") }
                        TextButton(onClick = { dismiss(entry) }) { Text("Close") }
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Adding link to download queue"))
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun QuickOptionsSheet(entry: PendingShare, url: String, settings: DownloadSettings) {
        val defaults = remember { container.preferences.optionsFor(url) }
        val platform = platformDisplayName(videoPlatform(url))
        val urlSummary = shareUrlSummary(url)
        val canHavePhotos = canContainPhotoPost(url)
        val photoOnlyRoute = usesPhotoPostRoute(url)
        val isPlaylist = VideoLink.isPlaylistUrl(url)

        val semantics = LocalSnapTokSemanticColors.current
        var quality by rememberSaveable { mutableIntStateOf(defaults.qualityHeight) }
        var audioOnly by rememberSaveable { mutableStateOf(if (photoOnlyRoute) false else defaults.audioOnly) }
        var photoMode by rememberSaveable { mutableStateOf(defaults.photoMode) }
        var slideSeconds by rememberSaveable { mutableIntStateOf(defaults.slideSeconds) }
        var slideMusic by rememberSaveable { mutableStateOf(defaults.slideMusic) }
        var saveWholePlaylist by rememberSaveable { mutableStateOf(settings.playlistMode == "whole") }
        val effectiveAudio = audioOnly && !photoOnlyRoute
        val photoDraft = defaults.copy(photoMode = photoMode, slideSeconds = slideSeconds, slideMusic = slideMusic)
        val destinationLabel = saveDestination(
            batch = false,
            audio = effectiveAudio,
            photoOnlyRoute = photoOnlyRoute,
            options = photoDraft,
        )
        val showQuality = !effectiveAudio && !(photoOnlyRoute && photoMode == "images")
        val ctaLabel = when {
            entry.submitting -> "Adding to queue…"
            isPlaylist && saveWholePlaylist -> "Save playlist"
            effectiveAudio -> "Save audio"
            photoOnlyRoute && photoMode == "images" -> "Save photos"
            photoOnlyRoute && photoMode == "slideshow" -> "Save slideshow"
            else -> "Save now"
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { dismiss(entry) }
                .safeDrawingPadding()
                .padding(16.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(26.dp)),
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Quick save", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                            Text(
                                if (urlSummary != null) "$platform · $urlSummary" else platform,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { dismiss(entry) }, enabled = !entry.submitting || entry.reading) { Text("Cancel") }
                    }

                    TitaniumHairline()

                    if (isPlaylist) {
                        ChoiceRow(
                            title = "Playlist link",
                            choices = listOf(
                                "single" to "Single item",
                                "whole" to "Whole playlist (up to ${settings.playlistCap})",
                            ),
                            selected = if (saveWholePlaylist) "whole" else "single",
                        ) { saveWholePlaylist = it == "whole" }
                        TitaniumHairline()
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = SnapTokLayout.TouchTarget)
                            .toggleable(
                                value = effectiveAudio,
                                enabled = !photoOnlyRoute && !entry.submitting,
                                role = Role.Switch,
                                onValueChange = { audioOnly = it },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Audio only",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (photoOnlyRoute) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            )
                            SettingsDetail(
                                when {
                                    photoOnlyRoute -> "Unavailable for photo posts"
                                    defaults.audioFormat == "original" -> "Original quality"
                                    else -> "M4A (Compatible)"
                                },
                            )
                        }
                        Switch(checked = effectiveAudio, onCheckedChange = null, enabled = !photoOnlyRoute && !entry.submitting)
                    }

                    if (canHavePhotos && !effectiveAudio) {
                        TitaniumHairline()
                        PhotoOptions(
                            options = photoDraft,
                            scope = PhotoOptionsScope.CurrentDownload,
                            reduceMotion = settings.reduceMotion,
                        ) { updated ->
                            photoMode = updated.photoMode
                            slideSeconds = updated.slideSeconds
                            slideMusic = updated.slideMusic
                        }
                    } else if (canHavePhotos && effectiveAudio) {
                        SettingsDetail("Audio only skips photo carousels. Turn it off for Images or Slideshow.")
                    }

                    if (showQuality) {
                        TitaniumHairline()
                        Text("Video quality", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(0, 1080, 720, 480).forEach { h ->
                                FilterChip(
                                    selected = quality == h,
                                    onClick = { quality = h },
                                    label = { Text(VideoQuality.label(h)) },
                                    modifier = Modifier.semantics {
                                        role = Role.RadioButton
                                        stateDescription = if (quality == h) "Selected" else "Not selected"
                                    },
                                )
                            }
                        }
                    }

                    TitaniumHairline()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(SnapIcons.FolderOpen, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text("Save to", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(destinationLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    entry.error?.let {
                        Text(
                            it,
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Button(
                        onClick = {
                            val chosen = defaults.copy(
                                qualityHeight = quality,
                                audioOnly = effectiveAudio,
                                photoMode = photoMode,
                                slideSeconds = slideSeconds,
                                slideMusic = slideMusic,
                            )
                            saveFromSheet(entry, chosen, isPlaylist && saveWholePlaylist)
                        },
                        enabled = !entry.submitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .titaniumPressScale(enabled = !entry.submitting, reduceMotion = settings.reduceMotion),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        if (entry.submitting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        else Icon(SnapIcons.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(ctaLabel)
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_OPTIONS = "app.snaptok.SHARE_OPTIONS"
        private const val STATE_TEXTS = "pendingTexts"
        private const val STATE_LINKS = "pendingLinks"
        private const val STATE_SHEETS = "pendingSheets"
        private const val STATE_HANDED_OVER = "pendingHandedOver"
        private const val STATE_KEYS = "pendingKeys"
        private const val STATE_ERRORS = "pendingErrors"
        /** A job in one of these states has been scheduled. */
        private val RUNNING = setOf(JobStatus.DOWNLOADING, JobStatus.SAVING, JobStatus.RETRYING)
        internal const val UNCONFIRMED = "SnapTok couldn’t confirm this was added. Check Library before saving it again."

        /** Opens the options sheet for a link, for a one-tap save that needs a choice. */
        fun optionsIntent(context: Context, text: String): Intent =
            Intent(context, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text).putExtra(EXTRA_OPTIONS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

private val SaveResult.failed get() = outcome == SaveOutcome.FAILED || outcome == SaveOutcome.NEEDS_ACTION

private fun Intent.sharedPostText(): String {
    val extra = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val item = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val link = item?.uri?.takeIf { it.scheme in setOf("http", "https") }
    return listOfNotNull(extra, item?.text?.toString(), link?.toString()).distinct().joinToString("\n")
}
