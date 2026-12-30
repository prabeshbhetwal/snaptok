package app.snaptok.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Query only the app's known Gallery ids. A folder provider may offer only per-document queries. */
internal suspend fun ContentResolver.fileStats(values: Collection<String>): Map<String, MediaStats> {
    val result = mutableMapOf<String, MediaStats>()
    val gallery = values.distinct().map(String::toUri).filter {
        it.scheme == "content" && it.authority == MediaStore.AUTHORITY && it.lastPathSegment?.toLongOrNull() != null
    }.groupBy { ContentUris.removeId(it) }
    val columns = arrayOf(MediaStore.MediaColumns._ID, OpenableColumns.SIZE,
        MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.DATE_MODIFIED)
    for ((base, uris) in gallery) for (chunk in uris.chunked(400)) {
        currentCoroutineContext().ensureActive()
        val ids = chunk.associateBy { it.lastPathSegment!! }
        val selection = "${columns.first()} IN (${ids.keys.joinToString { "?" }})"
        runCatching {
            query(base, columns, selection, ids.keys.toTypedArray(), null)?.use { rows ->
                while (rows.moveToNext()) {
                    val uri = ids[rows.getString(0)]?.toString() ?: continue
                    result[uri] = MediaStats(uri, rows.optionalLong(1), rows.optionalLong(2), rows.optionalLong(3))
                }
            }
        }
    }
    for (value in values) {
        currentCoroutineContext().ensureActive()
        if (value in result) continue
        val uri = value.toUri()
        val stats = if (uri.scheme == "file") {
            uri.path?.let { java.io.File(it) }?.takeIf { it.isFile }?.let { MediaStats(value, it.length(), null, it.lastModified()) }
        } else {
            documentStats(uri, arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED))
                ?: documentStats(uri, arrayOf(OpenableColumns.SIZE))
        }
        if (stats != null) result[value] = stats
    }
    return result
}

private fun android.database.Cursor.optionalLong(index: Int) =
    if (index < 0 || isNull(index)) null else getLong(index).takeIf { it >= 0 }

private fun ContentResolver.documentStats(uri: Uri, projection: Array<String>) = runCatching {
    query(uri, projection, null, null, null)?.use {
        if (!it.moveToFirst()) null else MediaStats(uri.toString(), it.optionalLong(it.getColumnIndex(OpenableColumns.SIZE)),
            null, it.optionalLong(it.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)))
    }
}.getOrNull()

/** Never decode a poster frame to sort. Reuse durations only while the provider confirms the same revision. */
internal suspend fun loadSortMetadata(
    context: Context,
    dao: DownloadDao,
    uris: List<String>,
    needDuration: Boolean,
): Map<String, MediaStats> = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val current = resolver.fileStats(uris)
    val cached = dao.mediaStats().associateBy { it.uri }
    val stats = HashMap<String, MediaStats>(uris.size)
    val changed = mutableListOf<MediaStats>()
    for (uri in uris) {
        currentCoroutineContext().ensureActive()
        val row = current[uri]
        val prior = cached[uri]
        val known = row?.durationMs ?: prior?.takeIf {
            row != null && it.modified != null && it.modified == row.modified && it.sizeBytes == row.sizeBytes
        }?.durationMs
        val duration = known ?: if (needDuration) runCatching {
            val source = uri.toUri()
            if (resolver.getType(source)?.startsWith("image/") == true) 0L else MediaMetadataRetriever().use {
                it.setDataSource(context, source)
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
        }.getOrNull() else null
        val entry = MediaStats(uri, row?.sizeBytes, duration, row?.modified)
        stats[uri] = entry
        if (entry != prior) changed += entry
        if (changed.size == 128) {
            dao.storeStats(changed.toList())
            changed.clear()
        }
    }
    if (changed.isNotEmpty()) dao.storeStats(changed)
    dao.pruneStats()
    stats
}
