package app.snaptok.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as SnapTokApplication).container
        val settings = container.preferences.snapshot()
        val mimeType = intent.type?.substringBefore(';')?.trim()?.lowercase()
        val text = if (intent.action == Intent.ACTION_SEND && mimeType == "text/plain") {
            intent.sharedPostText()
        } else {
            ""
        }

        val forceOptionsSheet = intent.component?.className?.endsWith("ShareOptionsAlias") == true
        if ((settings.shareMode == "sheet" || forceOptionsSheet) && text.isNotBlank()) {
            val parsed = runCatching {
                VideoLink.parse(text, allowAnyHttps = settings.allowAnyHttps, allowPlaylists = true)
            }.getOrNull()
            if (parsed != null) {
                showQuickOptionsSheet(parsed.url, settings)
                return
            }
        }
        queueLinkInstant(text)
    }

    private fun queueLinkInstant(text: String) {
        val container = (application as SnapTokApplication).container
        val settings = container.preferences.snapshot()
        val error = mutableStateOf<String?>(null)

        setContent {
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor) {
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
                                error.value ?: "Adding to your download queue…",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (error.value != null) {
                                TextButton(onClick = { finish() }) { Text("Close") }
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel("Adding link to download queue"))
                            }
                        }
                    }
                }
            }
        }

        lifecycleScope.launch {
            try {
                val message = container.queue.enqueue(text)
                Toast.makeText(this@ShareActivity, message, Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = if (e is IllegalArgumentException) {
                    e.message
                } else {
                    "Could not schedule this download. Open SnapTok to recover the queue."
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    private fun showQuickOptionsSheet(url: String, settings: DownloadSettings) {
        val container = (application as SnapTokApplication).container
        val defaults = container.preferences.optionsFor(url)
        val platform = platformDisplayName(videoPlatform(url))
        val urlSummary = shareUrlSummary(url)
        val canHavePhotos = canContainPhotoPost(url)
        val photoOnlyRoute = usesPhotoPostRoute(url)
        val isPlaylist = VideoLink.isPlaylistUrl(url)

        setContent {
            SnapTokTheme(mode = settings.theme, dynamicColor = settings.dynamicColor) {
                val semantics = LocalSnapTokSemanticColors.current
                var quality by rememberSaveable { mutableIntStateOf(defaults.qualityHeight) }
                var audioOnly by rememberSaveable { mutableStateOf(if (photoOnlyRoute) false else defaults.audioOnly) }
                var photoMode by rememberSaveable { mutableStateOf(defaults.photoMode) }
                var slideSeconds by rememberSaveable { mutableIntStateOf(defaults.slideSeconds) }
                var slideMusic by rememberSaveable { mutableStateOf(defaults.slideMusic) }
                var saveWholePlaylist by rememberSaveable { mutableStateOf(settings.playlistMode == "whole") }
                var submitting by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }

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
                    submitting -> "Adding to queue…"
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
                        ) { if (!submitting) finish() }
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
                                TextButton(onClick = { finish() }, enabled = !submitting) { Text("Cancel") }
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
                                        enabled = !photoOnlyRoute && !submitting,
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
                                Switch(checked = effectiveAudio, onCheckedChange = null, enabled = !photoOnlyRoute && !submitting)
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

                            error?.let {
                                Text(
                                    it,
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }

                            Button(
                                onClick = {
                                    if (submitting) return@Button
                                    submitting = true
                                    error = null
                                    val chosen: DownloadOptions = defaults.copy(
                                        qualityHeight = quality,
                                        audioOnly = effectiveAudio,
                                        photoMode = photoMode,
                                        slideSeconds = slideSeconds,
                                        slideMusic = slideMusic,
                                    )
                                    lifecycleScope.launch {
                                        try {
                                            val msg = if (isPlaylist && saveWholePlaylist) {
                                                val fetched = container.engine.inspect(
                                                    url = url,
                                                    playlistCap = settings.playlistCap,
                                                    useCookies = chosen.useCookies,
                                                )
                                                val itemUrls = fetched.items.mapNotNull { it.url.takeIf(String::isNotBlank) }
                                                if (itemUrls.isNotEmpty()) {
                                                    container.queue.enqueuePlaylist(itemUrls, chosen, cap = settings.playlistCap)
                                                } else {
                                                    container.queue.enqueue(url, chosen)
                                                }
                                            } else {
                                                container.queue.enqueue(url, chosen)
                                            }
                                            Toast.makeText(this@ShareActivity, msg, Toast.LENGTH_SHORT).show()
                                            finish()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            submitting = false
                                            error = e.message ?: "Could not queue this download."
                                        }
                                    }
                                },
                                enabled = !submitting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .titaniumPressScale(enabled = !submitting, reduceMotion = settings.reduceMotion),
                                shape = RoundedCornerShape(18.dp),
                            ) {
                                if (submitting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                else Icon(SnapIcons.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(ctaLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Intent.sharedPostText(): String {
    val extra = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val item = clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
    val link = item?.uri?.takeIf { it.scheme in setOf("http", "https") }
    return listOfNotNull(extra, item?.text?.toString(), link?.toString()).distinct().joinToString("\n")
}
