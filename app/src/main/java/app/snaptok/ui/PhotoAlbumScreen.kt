package app.snaptok.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.net.toUri
import app.snaptok.data.DownloadJob
import app.snaptok.data.MediaOutput
import app.snaptok.data.outputs
import kotlinx.coroutines.launch

/**
 * The saved items in the order of the source. A slideshow is made from the photos, so it is not one of them.
 * The player, the Library and the Save tab all decide here whether an entry is an album.
 */
internal class AlbumMedia(outputs: List<MediaOutput>) {
    private val media = outputs.filter { it.isVideo || it.mimeType.startsWith("image/") }
    val slideshow: MediaOutput? = media.firstOrNull()?.takeIf { first ->
        first.isVideo && !first.kept && media.any { !it.isVideo && !it.kept } &&
            media.drop(1).none { it.isVideo && !it.kept } && !mixedPostTitle.containsMatchIn(first.label)
    }
    val pages: List<MediaOutput> = media - setOfNotNull(slideshow)
    val isAlbum = media.size > 1 || media.any { !it.isVideo }
    val hasVideos = pages.any { it.isVideo }
    val openLabel = if (hasVideos) "Open album" else "Open photos"
    val actionsLabel = if (hasVideos) "Album actions" else "Photo album actions"
    val countLabel = when {
        pages.size == 1 && hasVideos -> "1 video"
        pages.all { it.isVideo } -> "${pages.size} videos"
        hasVideos -> "${pages.size} items"
        pages.size == 1 -> "Photo"
        else -> "${pages.size} photos"
    }

    private companion object {
        val mixedPostTitle = Regex("^[0-9]+ items · ")
    }
}

internal val MediaOutput.isVideo get() = mimeType.startsWith("video/")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoAlbumScreen(job: DownloadJob, close: () -> Unit) {
    val context = LocalContext.current
    val files = remember(job) { job.outputs() }
    val album = remember(files) { AlbumMedia(files) }
    val shareFiles = rememberFileShare(files)
    val pages = album.pages
    if (pages.isEmpty()) {
        LaunchedEffect(job.id) { close() }
        return
    }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalEffectiveReduceMotion.current
    // Saved, because turning the screen for a video recreates this screen.
    var playingUri by rememberSaveable(job.id) { mutableStateOf<String?>(null) }
    var controlsVisible by rememberSaveable(job.id) { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var resetZoomToken by remember { mutableIntStateOf(0) }
    val pageCache = remember(job.id) { AlbumPageCache() }
    DisposableEffect(pageCache) { onDispose { pageCache.evictAll() } }
    LaunchedEffect(pager.currentPage) { zoomed = false }
    playingUri?.let { uri ->
        // The whole entry goes along: it has the subtitles of this video.
        PlayerScreen(job.copy(mediaUri = uri)) { playingUri = null }
        return
    }
    val index = pager.currentPage.coerceIn(pages.indices)
    val current = pages[index]
    fun turnTo(page: Int) {
        scope.launch { if (reduceMotion) pager.scrollToPage(page) else pager.animateScrollToPage(page) }
    }

    Dialog(onDismissRequest = { if (controlsVisible) close() else controlsVisible = true }, properties = EdgeToEdgeDialog) {
        // Use dark gallery canvas so photos pop without glare across both light and dark app themes.
        SnapTokTheme("dark", reduceMotion = reduceMotion) {
            Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
                DialogSystemBars(hidden = !controlsVisible)
                Box(Modifier.fillMaxSize()) {
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 1,
                        userScrollEnabled = !zoomed,
                    ) { page ->
                        AlbumPage(
                            page = pages[page],
                            position = "${page + 1} of ${pages.size}",
                            active = pager.currentPage == page,
                            cache = pageCache,
                            resetToken = resetZoomToken,
                            controlsVisible = controlsVisible,
                            onToggleControls = { controlsVisible = !controlsVisible },
                            onZoomed = { if (pager.currentPage == page) zoomed = it },
                            onPlay = { playingUri = pages[page].uri },
                        )
                    }
                    if (controlsVisible) {
                        AlbumHeader(
                            position = "${index + 1} of ${pages.size}",
                            zoomed = zoomed,
                            onResetZoom = { resetZoomToken++ },
                            close = close,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                        Column(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(albumScrim)
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                AlbumButton("Previous", enabled = index > 0) { turnTo(index - 1) }
                                AlbumButton("Next", enabled = index < pages.lastIndex) { turnTo(index + 1) }
                            }
                            album.slideshow?.let { slideshow ->
                                FilledTonalButton(onClick = { playingUri = slideshow.uri }, modifier = Modifier.fillMaxWidth()) { Text("Play slideshow") }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                                AlbumButton(if (current.isVideo) "Share video" else "Share photo") { shareSaved(context, job.only(current)) }
                                if (files.count { !it.unfinished } > 1) {
                                    AlbumButton("Choose files", onClick = shareFiles)
                                }
                                AlbumButton(if (current.isVideo) "Open video" else "Open image") {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW).setDataAndType(current.uri.toUri(), current.mimeType)
                                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                        )
                                    }.onFailure {
                                        Toast.makeText(context, "Could not open this item in another app.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Dark enough for white text over a white photo. */
private val albumScrim = Color.Black.copy(alpha = .7f)

@Composable
private fun AlbumButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget)) { Text(label) }
}

@Composable
private fun AlbumHeader(position: String, zoomed: Boolean, onResetZoom: () -> Unit, close: () -> Unit, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().background(albumScrim)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            position,
            Modifier.weight(1f).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleLarge,
        )
        if (zoomed) AlbumButton("Reset zoom", onClick = onResetZoom)
        AlbumButton("Done", onClick = close)
    }
}
