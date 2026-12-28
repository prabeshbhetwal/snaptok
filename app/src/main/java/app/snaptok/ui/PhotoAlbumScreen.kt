package app.snaptok.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.snaptok.data.DownloadJob
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
private val albumDecodeDispatcher = Dispatchers.IO.limitedParallelism(2)

/**
 * The saved items in the order of the source. A slideshow is made from the photos, so it is not one of them.
 * The player, the Library and the Save tab all decide here whether an entry is an album.
 */
internal class AlbumMedia(outputs: List<MediaOutput>) {
    private val media = outputs.filter { it.isVideo || it.mimeType.startsWith("image/") }
    val slideshow: MediaOutput? = media.firstOrNull()?.takeIf { first ->
        first.isVideo && media.size > 1 && media.drop(1).none { it.isVideo && !it.kept } && !mixedPostTitle.containsMatchIn(first.label)
    }
    val pages: List<MediaOutput> = media - setOfNotNull(slideshow)
    val isAlbum = media.size > 1 || media.any { !it.isVideo }
    val hasVideos = pages.any { it.isVideo }
    val openLabel = if (hasVideos) "Open album" else "Open photos"
    val actionsLabel = if (hasVideos) "Album actions" else "Photo album actions"
    val countLabel = when {
        pages.all { it.isVideo } -> "${pages.size} videos"
        hasVideos -> "${pages.size} items"
        pages.size == 1 -> "Photo"
        else -> "${pages.size} photos"
    }

    private companion object {
        val mixedPostTitle = Regex("^[0-9]+ items · ")
    }
}

private val MediaOutput.isVideo get() = mimeType.startsWith("video/")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoAlbumScreen(job: DownloadJob, close: () -> Unit) {
    val context = LocalContext.current
    val album = remember(job.outputsJson) { AlbumMedia(job.outputs()) }
    val pages = album.pages
    if (pages.isEmpty()) {
        LaunchedEffect(job.id) { close() }
        return
    }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalEffectiveReduceMotion.current
    var playing by remember { mutableStateOf<MediaOutput?>(null) }
    var currentScale by remember { mutableFloatStateOf(1f) }
    var resetZoomToken by remember { mutableIntStateOf(0) }
    val pageCache = remember(job.id) {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 12L).toInt().coerceIn(8 * 1024, 24 * 1024)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    DisposableEffect(pageCache) { onDispose { pageCache.evictAll() } }
    LaunchedEffect(pager.currentPage) { currentScale = 1f }
    playing?.let { video ->
        PlayerScreen(job.copy(mediaUri = video.uri, outputsJson = encodeOutputs(listOf(video)))) { playing = null }
        return
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Use dark gallery canvas so photos pop without glare across both light and dark app themes.
        SnapTokTheme("dark") {
            Surface(Modifier.fillMaxSize(), color = Color.Black) {
                Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${pager.currentPage + 1} of ${pages.size}",
                            Modifier.weight(1f).semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (currentScale > 1.05f) {
                            TextButton(
                                onClick = {
                                    currentScale = 1f
                                    resetZoomToken++
                                },
                                modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget),
                            ) { Text("Reset zoom") }
                        }
                        TextButton(onClick = close, modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget)) { Text("Done") }
                    }
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        beyondViewportPageCount = 1,
                        userScrollEnabled = currentScale <= 1.02f,
                    ) { index ->
                        if (pages[index].isVideo) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                FilledTonalButton(
                                    onClick = { playing = pages[index] },
                                    modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget).semanticsLabel("Play video ${index + 1} of ${pages.size}"),
                                ) { Text("Play video") }
                            }
                            return@HorizontalPager
                        }
                        val imageUri = pages[index].uri
                        val cached = remember(imageUri) { pageCache.get(imageUri) }
                        val state by produceState<Pair<Boolean, Bitmap?>>((cached != null) to cached, imageUri) {
                            val existing = pageCache.get(imageUri)
                            if (existing != null) {
                                value = true to existing
                                return@produceState
                            }
                            value = false to null
                            val decoded = withContext(albumDecodeDispatcher) {
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                val uri = imageUri.toUri()
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                                    var sample = 1
                                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
                                    context.contentResolver.openInputStream(uri)?.use {
                                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                                    }
                                }.getOrNull()
                            }
                            if (decoded != null) pageCache.put(imageUri, decoded)
                            value = true to decoded
                        }
                        val bitmap = state.second
                        if (bitmap != null) {
                            ZoomableAlbumImage(
                                bitmap = bitmap,
                                description = "Photo ${index + 1} of ${pages.size}",
                                activePage = pager.currentPage == index,
                                resetToken = resetZoomToken,
                                onScaleChanged = { scale ->
                                    if (pager.currentPage == index) currentScale = scale
                                },
                            )
                        } else if (!state.first) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.semanticsLabel("Loading photo ${index + 1} of ${pages.size}"))
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Image unavailable. Check its saved folder.")
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(
                            enabled = pager.currentPage > 0,
                            modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget),
                            onClick = {
                                scope.launch {
                                    if (reduceMotion) pager.scrollToPage(pager.currentPage - 1)
                                    else pager.animateScrollToPage(pager.currentPage - 1)
                                }
                            },
                        ) { Text("Previous") }
                        TextButton(
                            enabled = pager.currentPage < pages.lastIndex,
                            modifier = Modifier.heightIn(min = SnapTokLayout.TouchTarget),
                            onClick = {
                                scope.launch {
                                    if (reduceMotion) pager.scrollToPage(pager.currentPage + 1)
                                    else pager.animateScrollToPage(pager.currentPage + 1)
                                }
                            },
                        ) { Text("Next") }
                    }
                    album.slideshow?.let { slideshow ->
                        FilledTonalButton(onClick = { playing = slideshow }, modifier = Modifier.fillMaxWidth()) { Text("Play slideshow") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                        TextButton(onClick = { shareSaved(context, job) }) { Text("Share all") }
                        TextButton(onClick = {
                            val item = pages[pager.currentPage]
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(item.uri.toUri(), item.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }.onFailure {
                                Toast.makeText(context, "Could not open this item in another app.", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(if (pages[pager.currentPage].isVideo) "Open video" else "Open image") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableAlbumImage(
    bitmap: Bitmap,
    description: String,
    activePage: Boolean,
    resetToken: Int,
    onScaleChanged: (Float) -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val latestOnScaleChanged by rememberUpdatedState(onScaleChanged)

    LaunchedEffect(activePage, resetToken) {
        if (!activePage || resetToken > 0) {
            scale = 1f
            offset = Offset.Zero
            if (activePage) latestOnScaleChanged(1f)
        }
    }

    fun clampOffset(candidate: Offset, targetScale: Float): Offset {
        if (targetScale <= 1.01f || viewport.width == 0 || viewport.height == 0) return Offset.Zero
        val maxX = ((viewport.width * (targetScale - 1f)) / 2f).coerceAtLeast(0f)
        val maxY = ((viewport.height * (targetScale - 1f)) / 2f).coerceAtLeast(0f)
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        val next = if (scale > 1.05f) 1f else 2.5f
                        scale = next
                        offset = if (next <= 1.05f) Offset.Zero else clampOffset(offset, next)
                        latestOnScaleChanged(next)
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (pressed >= 2 || scale > 1.02f) {
                            val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                            scale = nextScale
                            offset = clampOffset(offset + panChange, nextScale)
                            latestOnScaleChanged(nextScale)
                            if (pressed >= 2 || nextScale > 1.02f) {
                                event.changes.forEach { change ->
                                    if (change.position != change.previousPosition) change.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (scale < 1.05f) {
                        scale = 1f
                        offset = Offset.Zero
                        latestOnScaleChanged(1f)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = description,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
            contentScale = ContentScale.Fit,
        )
    }
}
