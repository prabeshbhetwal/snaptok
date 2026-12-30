package app.snaptok.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.snaptok.data.MediaOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

private const val PHOTO_EDGE = 2048
private const val POSTER_EDGE = 1280

@OptIn(ExperimentalCoroutinesApi::class)
private val albumDecodeDispatcher = Dispatchers.IO.limitedParallelism(2)

internal class AlbumPageCache : LruCache<String, Bitmap>(
    (Runtime.getRuntime().maxMemory() / 1024L / 12L).toInt().coerceIn(8 * 1024, 24 * 1024),
) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
}

private suspend fun loadPage(context: Context, page: MediaOutput): Bitmap? = withContext(albumDecodeDispatcher) {
    runCatching {
        val uri = page.uri.toUri()
        if (page.isVideo) MediaMetadataRetriever().use { it.setDataSource(context, uri); it.posterFrame(POSTER_EDGE) }
        else decodeStill(context.contentResolver, uri, PHOTO_EDGE)?.bitmap
    }.getOrNull()
}

private fun toggleControlsAction(controlsVisible: Boolean, toggle: () -> Unit) =
    CustomAccessibilityAction(if (controlsVisible) "Hide controls" else "Show controls") { toggle(); true }

/** One item of an album. [position] such as "2 of 5" names it for screen readers. */
@Composable
internal fun AlbumPage(
    page: MediaOutput,
    position: String,
    active: Boolean,
    cache: AlbumPageCache,
    resetToken: Int,
    controlsVisible: Boolean,
    onToggleControls: () -> Unit,
    onZoomed: (Boolean) -> Unit,
    onPlay: () -> Unit,
) {
    val context = LocalContext.current
    val cached = remember(page.uri) { cache.get(page.uri) }
    val state by produceState<Pair<Boolean, Bitmap?>>(initialValue = (cached != null) to cached, page.uri) {
        value = (cached != null) to cached
        val bitmap = cached ?: loadPage(context, page)?.also { cache.put(page.uri, it) }
        value = true to bitmap
    }
    val (loaded, bitmap) = state
    if (bitmap != null && !page.isVideo) {
        ZoomablePhoto(bitmap, "Photo $position", active, resetToken, controlsVisible, onToggleControls, onZoomed)
        return
    }
    val toggle by rememberUpdatedState(onToggleControls)
    Box(
        // Not merged, so that "Play video" keeps its own focus.
        Modifier.fillMaxSize()
            .semantics {
                contentDescription = "${if (page.isVideo) "Video" else "Photo"} $position"
                customActions = listOf(toggleControlsAction(controlsVisible) { toggle() })
            }
            .pointerInput(Unit) { detectTapGestures { toggle() } },
        contentAlignment = Alignment.Center,
    ) {
        when {
            // The button works before the poster is ready, and without one if the video has no readable frame.
            page.isVideo -> {
                bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                FilledTonalButton(
                    onClick = onPlay,
                    modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget).semanticsLabel("Play video $position"),
                ) {
                    Icon(SnapIcons.PlayArrow, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(SnapTokLayout.ItemGap))
                    Text("Play video")
                }
            }
            !loaded -> CircularProgressIndicator(Modifier.semanticsLabel("Loading photo $position"))
            else -> Text("Image unavailable. Check its saved folder.", Modifier.padding(24.dp), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ZoomablePhoto(
    bitmap: Bitmap,
    description: String,
    active: Boolean,
    resetToken: Int,
    controlsVisible: Boolean,
    onToggleControls: () -> Unit,
    onZoomed: (Boolean) -> Unit,
) {
    var zoom by remember(bitmap) { mutableStateOf(AlbumZoom()) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val latestZoomed by rememberUpdatedState(onZoomed)
    val latestToggle by rememberUpdatedState(onToggleControls)
    val photo = remember(bitmap) { IntSize(bitmap.width, bitmap.height) }

    fun update(next: AlbumZoom) {
        zoom = next
        latestZoomed(next.active)
    }
    fun zoomAt(point: Offset, scale: Float) = update(zoom.transformed(viewport, photo, point, point, scale / zoom.scale))
    fun zoomAtCentre(scale: Float): Boolean {
        zoomAt(Offset(viewport.width / 2f, viewport.height / 2f), scale)
        return true
    }

    LaunchedEffect(active, resetToken) {
        if (!active) zoom = AlbumZoom() else if (resetToken > 0) update(AlbumZoom())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged {
                viewport = it
                if (zoom.active) update(AlbumZoom())
            }
            .pointerInput(bitmap) {
                detectTapGestures(
                    onTap = { latestToggle() },
                    onDoubleTap = { point -> if (zoom.active) update(AlbumZoom()) else zoomAt(point, 2.5f) },
                )
            }
            .pointerInput(bitmap) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var travelled = Offset.Zero
                    var dragging = false
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        val from = event.calculateCentroid(useCurrent = false)
                        val to = event.calculateCentroid(useCurrent = true)
                        // Unspecified while a finger has only just landed or lifted.
                        if (from != Offset.Unspecified && to != Offset.Unspecified) {
                            travelled += to - from
                            // A finger that only trembles is still a tap, which a consumed movement would cancel.
                            if (pressed >= 2 || (zoom.active && travelled.getDistance() > viewConfiguration.touchSlop)) dragging = true
                            if (dragging) {
                                update(zoom.transformed(viewport, photo, from, to, event.calculateZoom()))
                                event.changes.forEach { if (it.position != it.previousPosition) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (!zoom.active) update(AlbumZoom())
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = description,
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Zoom in") { zoomAtCentre(minOf(zoom.scale * 2f, MAX_ALBUM_ZOOM)) },
                        CustomAccessibilityAction("Zoom out") { zoomAtCentre(maxOf(zoom.scale / 2f, 1f)) },
                        toggleControlsAction(controlsVisible) { latestToggle() },
                    )
                }
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                },
            contentScale = ContentScale.Fit,
        )
    }
}
