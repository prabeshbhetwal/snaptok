package app.snaptok.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/** Enough for a cropped portrait video in the widest Library card, at about 1 MB each. */
private const val THUMBNAIL_EDGE = 640

internal data class SavedMediaDetails(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bytes: Long?,
    val hasAudio: Boolean,
    val thumbnail: Bitmap?,
    val photo: Boolean = false,
)

/** Bounded in-memory cache + bounded decoder pool avoiding redundant MediaMetadataRetriever / BitmapFactory I/O on scroll. */
internal object SavedMediaCache {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val decoderDispatcher = Dispatchers.IO.limitedParallelism(2)

    private val maxKb: Int = (Runtime.getRuntime().maxMemory() / 1024L / 12L)
        .toInt()
        .coerceIn(4 * 1024, 24 * 1024)

    /** Sizes and lengths outlive their thumbnails here, so sorting a long Library does not depend on what still fits. */
    private val evicted = LruCache<String, SavedMediaDetails>(5_000)

    private val cache = object : LruCache<String, SavedMediaDetails>(maxKb) {
        override fun sizeOf(key: String, value: SavedMediaDetails): Int =
            ((value.thumbnail?.allocationByteCount ?: 0) / 1024).coerceAtLeast(1)

        override fun entryRemoved(wasEvicted: Boolean, key: String, old: SavedMediaDetails, new: SavedMediaDetails?) {
            if (wasEvicted) evicted.put(key, old.copy(thumbnail = null))
        }
    }

    /** What is known about the file. Its thumbnail may be gone; [loaded] has only entries that are complete. */
    fun peek(uri: String): SavedMediaDetails? = cache.get(uri) ?: evicted.get(uri)

    fun loaded(uri: String): SavedMediaDetails? = cache.get(uri)

    suspend fun getOrLoad(context: Context, uri: String): SavedMediaDetails? {
        cache.get(uri)?.let { return it }
        val loaded = withContext(decoderDispatcher) {
            runCatching { readSavedMedia(context, uri.toUri()) }.getOrNull()
        }
        if (loaded != null) cache.put(uri, loaded)
        return loaded
    }

    fun evict(uri: String?) {
        if (uri.isNullOrBlank()) return
        cache.remove(uri)
        evicted.remove(uri)
    }

    fun evictAll() {
        cache.evictAll()
        evicted.evictAll()
    }
}

@Composable
internal fun rememberSavedMedia(uri: String?): Pair<Boolean, SavedMediaDetails?> = key(uri) {
    val context = LocalContext.current
    val cached = remember(uri) { uri?.let(SavedMediaCache::loaded) }
    val state by produceState(initialValue = (cached != null) to cached, uri) {
        if (uri == null) {
            value = true to null
            return@produceState
        }
        val existing = SavedMediaCache.loaded(uri)
        if (existing != null) {
            value = true to existing
            return@produceState
        }
        value = false to null
        value = true to SavedMediaCache.getOrLoad(context, uri)
    }
    state
}

internal fun readSavedMedia(context: Context, uri: Uri): SavedMediaDetails {
    val bytes = context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }
    if (context.contentResolver.getType(uri)?.startsWith("image/") == true) {
        // Decoded at up to twice the size and then reduced, so the thumbnail is never softer than it has to be.
        val still = decodeStill(context.contentResolver, uri, THUMBNAIL_EDGE, decodeEdge = 2 * THUMBNAIL_EDGE)
        return SavedMediaDetails(still?.width ?: 0, still?.height ?: 0, 0, bytes, false, still?.bitmap, photo = true)
    }
    return MediaMetadataRetriever().use { reader ->
        reader.setDataSource(context, uri)
        fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0L
        val rotation = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
        // MediaStore caches its thumbnails on disk and invalidates them with the original.
        // Use the decoder for documents and providers without a usable thumbnail.
        val cached = if (uri.authority == MediaStore.AUTHORITY && width > 0 && height > 0) runCatching {
            context.contentResolver.loadThumbnail(uri, Size(THUMBNAIL_EDGE, THUMBNAIL_EDGE), null)
        }.getOrNull() else null
        SavedMediaDetails(
            if (rotation % 180 == 0L) width else height,
            if (rotation % 180 == 0L) height else width,
            number(MediaMetadataRetriever.METADATA_KEY_DURATION),
            bytes,
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
            cached ?: reader.posterFrame(THUMBNAIL_EDGE),
        )
    }
}

/** [album] describes an album with videos in place of the length and size of its first file. */
@Composable
internal fun SavedVideoDetails(uri: String, album: String? = null) {
    val context = LocalContext.current
    val semantics = LocalSnapTokSemanticColors.current
    val state = rememberSavedMedia(uri)
    val reservedHeight = (72 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    val media = state.second
    Row(
        Modifier.fillMaxWidth().heightIn(min = reservedHeight).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(SnapTokLayout.CardBorder, semantics.hairline, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            media?.thumbnail?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                ?: Icon(
                    if (media != null && media.width == 0 && !media.photo) SnapIcons.MusicNote else SnapIcons.VideoFile,
                    null,
                    Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        if (media == null) {
            Text(
                if (state.first) "File details unavailable" else "Reading file details…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (album != null) {
            Text("Saved · $album", style = MaterialTheme.typography.labelLarge)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val summary = when {
                    media.width > 0 -> "Saved · ${media.width} × ${media.height}"
                    media.photo -> "Saved photo"
                    else -> "Saved audio"
                }
                Text(summary, style = MaterialTheme.typography.labelLarge)
                val seconds = media.durationMs / 1000
                if (!media.hasAudio && !media.photo) Text("No audio track", style = MaterialTheme.typography.labelSmall)
                Text(
                    (if (media.photo) "Image" else formatDurationClock(seconds)) +
                        (media.bytes?.let { " · ${Formatter.formatFileSize(context, it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
