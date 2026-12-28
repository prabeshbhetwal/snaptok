package app.snaptok.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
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
import androidx.lifecycle.lifecycleScope
import app.snaptok.SnapTokApplication
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadOptions
import app.snaptok.data.DownloadSettings
import app.snaptok.data.PlaylistStep
import app.snaptok.data.SaveOutcome
import app.snaptok.data.linkSubmission
import app.snaptok.data.playlistStep
import kotlinx.coroutines.launch

/** One shared link waiting on this screen. An entry with a [url] is shown as the options sheet. */
private class PendingShare(val text: String, val url: String?, link: String?) {
    val id = (if (url != null) "sheet:" else "instant:") + (link ?: text)
    var submitting by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

class ShareActivity : ComponentActivity() {
    // Newest last. The last entry is on screen; older ones wait until saved or dismissed.
    private val pending = mutableStateListOf<PendingShare>()
    private val container get() = (application as SnapTokApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val texts = savedInstanceState?.getStringArrayList(STATE_TEXTS)
        if (texts == null) {
            accept(intent)
        } else {
            val sheetUrls = savedInstanceState?.getStringArrayList(STATE_SHEET_URLS).orEmpty()
            texts.forEachIndexed { index, text ->
                val url = sheetUrls.getOrNull(index)?.ifEmpty { null }
                add(PendingShare(text, url, url ?: parsedUrl(text)))
            }
        }

        setContent {
            val settings = remember { container.preferences.snapshot() }
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor) {
                val states = rememberSaveableStateHolder()
                pending.lastOrNull()?.let { entry ->
                    BackHandler(enabled = pending.size > 1) { if (!entry.submitting) done(entry) }
                    states.SaveableStateProvider(entry.id) {
                        key(entry) {
                            val url = entry.url
                            if (url == null) InstantCard(entry)
                            else QuickOptionsSheet(entry, url, remember { container.preferences.snapshot() })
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
        outState.putStringArrayList(STATE_SHEET_URLS, ArrayList(pending.map { it.url.orEmpty() }))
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
        val sheet = link != null && (settings.shareMode == "sheet" || forceOptionsSheet ||
            playlistStep(link, settings.playlistMode) == PlaylistStep.ASK)
        add(PendingShare(text, link.takeIf { sheet }, link))
    }

    /** Puts [entry] on screen. A link already waiting comes forward instead of being submitted twice. */
    private fun add(entry: PendingShare) {
        val waiting = pending.firstOrNull { it.id == entry.id }
        if (waiting != null) pending.remove(waiting)
        if (waiting != null && waiting.error == null) {
            pending.add(waiting)
        } else {
            pending.add(entry)
            if (entry.url == null) submitInstant(entry)
        }
    }

    private fun submitInstant(entry: PendingShare) {
        entry.submitting = true
        lifecycleScope.launch {
            val result = container.linkSubmission().submit(entry.text)
            if (result.outcome == SaveOutcome.FAILED || result.outcome == SaveOutcome.NEEDS_ACTION) {
                entry.submitting = false
                entry.error = result.message
            } else {
                saved(entry, result.message)
            }
        }
    }

    private fun saved(entry: PendingShare, message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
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
                        TextButton(onClick = { done(entry) }) { Text("Close") }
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
                ) { if (!entry.submitting) done(entry) }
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
                        TextButton(onClick = { done(entry) }, enabled = !entry.submitting) { Text("Cancel") }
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
                            if (entry.submitting) return@Button
                            entry.submitting = true
                            entry.error = null
                            val chosen: DownloadOptions = defaults.copy(
                                qualityHeight = quality,
                                audioOnly = effectiveAudio,
                                photoMode = photoMode,
                                slideSeconds = slideSeconds,
                                slideMusic = slideMusic,
                            )
                            lifecycleScope.launch {
                                val submission = container.linkSubmission()
                                val result = if (isPlaylist && saveWholePlaylist) submission.savePlaylist(url, chosen)
                                else submission.save(url, chosen)
                                if (result.outcome == SaveOutcome.FAILED) {
                                    entry.submitting = false
                                    entry.error = result.message
                                } else {
                                    saved(entry, result.message)
                                }
                            }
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
        private const val STATE_SHEET_URLS = "pendingSheetUrls"

        /** Opens the options sheet for a link, for a one-tap save that needs a choice. */
        fun optionsIntent(context: Context, text: String): Intent =
            Intent(context, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text).putExtra(EXTRA_OPTIONS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

private fun Intent.sharedPostText(): String {
    val extra = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val item = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val link = item?.uri?.takeIf { it.scheme in setOf("http", "https") }
    return listOfNotNull(extra, item?.text?.toString(), link?.toString()).distinct().joinToString("\n")
}
