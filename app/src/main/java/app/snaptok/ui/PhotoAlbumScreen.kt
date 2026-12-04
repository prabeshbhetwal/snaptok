package app.snaptok.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import app.snaptok.data.DownloadJob
import app.snaptok.data.outputs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoAlbumScreen(job: DownloadJob, close: () -> Unit) {
    val context = LocalContext.current
    val images = remember(job.outputsJson) { job.outputs().filter { it.mimeType.startsWith("image/") } }
    val video = remember(job.outputsJson) { job.outputs().firstOrNull { it.mimeType.startsWith("video/") } }
    if (images.isEmpty()) {
        LaunchedEffect(job.id) { close() }
        return
    }
    val pager = rememberPagerState { images.size }
    val scope = rememberCoroutineScope()
    var play by remember { mutableStateOf(false) }
    if (play && video != null) {
        PlayerScreen(job.copy(mediaUri = video.uri, outputsJson = "[]")) { play = false }
        return
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${pager.currentPage + 1} of ${images.size}",
                        Modifier.weight(1f).semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                    TextButton(onClick = close) { Text("Done") }
                }
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { index ->
                    val state by produceState<Pair<Boolean, android.graphics.Bitmap?>>(false to null, images[index].uri) {
                        value = false to null
                        val decoded = withContext(Dispatchers.IO) {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            val uri = images[index].uri.toUri()
                            runCatching {
                                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                                var sample = 1
                                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
                                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                            }.getOrNull()
                        }
                        value = true to decoded
                    }
                    val bitmap = state.second
                    if (bitmap != null) {
                        Image(bitmap.asImageBitmap(), "Photo ${index + 1} of ${images.size}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else if (!state.first) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.semanticsLabel("Loading photo ${index + 1} of ${images.size}"))
                        }
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Image unavailable. Check its saved folder.")
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = pager.currentPage > 0, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) { Text("Previous") }
                    TextButton(enabled = pager.currentPage < images.lastIndex, onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) { Text("Next") }
                }
                if (video != null) FilledTonalButton(onClick = { play = true }, modifier = Modifier.fillMaxWidth()) { Text("Play slideshow") }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SnapTokLayout.ItemGap)) {
                    TextButton(onClick = { shareSaved(context, job) }) { Text("Share all") }
                    TextButton(onClick = {
                        val item = images[pager.currentPage]
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(item.uri.toUri(), item.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure {
                            Toast.makeText(context, "Could not open image in an external viewer.", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Open image") }
                }
            }
        }
    }
}
