package app.snaptok.download

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import app.snaptok.data.DownloadDao
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal fun ContentResolver.matchesPublishedFile(uri: Uri, staged: File): Boolean {
    if (!staged.isFile || staged.length() == 0L) return false
    return try {
        openInputStream(uri)?.use { input ->
            val existing = DataInputStream(input)
            staged.inputStream().use { source ->
                val left = ByteArray(65536)
                val right = ByteArray(left.size)
                while (true) {
                    val count = source.read(left)
                    if (count < 0) break
                    existing.readFully(right, 0, count)
                    for (index in 0 until count) {
                        if (left[index] != right[index]) return false
                    }
                }
                existing.read() == -1
            }
        } ?: false
    } catch (_: IOException) { false }
    catch (_: SecurityException) { false }
    catch (_: IllegalArgumentException) { false }
    catch (_: UnsupportedOperationException) { false }
}

/** [created] is false when an identical file was already there, so undoing this publication must leave it alone. */
data class PublishedFile(val uri: String, val created: Boolean)

interface VideoPublisher {
    suspend fun publish(job: DownloadJob, video: DownloadedVideo): String
    /** Publishers that can return an existing file must override this. */
    suspend fun publishFile(job: DownloadJob, video: DownloadedVideo) = PublishedFile(publish(job, video), created = true)
    suspend fun remove(uri: String): Unit = throw IOException("This publisher cannot remove published files")
    /** True only when the file is certainly gone. */
    suspend fun isMissing(uri: String): Boolean = false
}

internal class ExportCleanupException(message: String, cause: Exception) : IOException(message, cause)

internal suspend fun VideoPublisher.publishExport(dao: DownloadDao, job: DownloadJob, video: DownloadedVideo): String {
    val (uri, created) = publishFile(job, video)
    try {
        if (dao.insert(job.copy(mediaUri = uri)) == -1L) throw IOException("The exported file could not be recorded.")
        return uri
    } catch (error: Exception) {
        if (!created) throw error
        try { remove(uri) }
        catch (cleanup: Exception) {
            if (cleanup !== error) error.addSuppressed(cleanup)
            val message = "The export failed and its file could not be removed. Restore folder access, then choose Delete partial files."
            val retained = try {
                dao.insert(job.copy(status = JobStatus.FAILED, mediaUri = uri, outputsJson = "[]", error = message)) != -1L
            } catch (receipt: Exception) {
                if (receipt !== error) error.addSuppressed(receipt)
                false
            }
            throw ExportCleanupException(
                if (retained) message else "The export failed and its file could not be removed. Restore folder access and delete the exported file in Files.",
                error,
            )
        }
        throw error
    }
}

class GalleryPublisher(private val context: Context) : VideoPublisher {
    override suspend fun remove(uri: String): Unit = withContext(Dispatchers.IO) {
        val value = uri.toUri()
        val resolver = context.contentResolver
        try {
            val removed = if (DocumentsContract.isDocumentUri(context, value)) {
                DocumentsContract.deleteDocument(resolver, value)
            } else {
                resolver.delete(value, null, null) > 0
            }
            if (!removed) {
                resolver.openFileDescriptor(value, "r")?.use { }
                throw IOException("Some files could not be deleted. Check folder access and retry.")
            }
        } catch (error: FileNotFoundException) {
            // Cloud documents can be listed but temporarily unreadable.
            if (!isMissing(uri)) throw error
        }
    }

    override suspend fun isMissing(uri: String): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.query(uri.toUri(), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { !it.moveToFirst() } == true
        } catch (_: Exception) { false }
    }

    override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = publishFile(job, video).uri

    override suspend fun publishFile(job: DownloadJob, video: DownloadedVideo): PublishedFile = withContext(Dispatchers.IO) {
        if (!video.file.isFile || video.file.length() <= 0 || (!video.photo && !video.subtitle && video.file.length() < 1024)) {
            throw IOException("Downloaded file is incomplete")
        }
        when {
            video.subtitle -> {
                if (video.file.readText().isBlank()) throw IOException("Downloaded subtitle file is empty")
            }
            video.photo -> {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(video.file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Downloaded image is invalid")
            }
            video.verified -> Unit
            else -> MediaMetadataRetriever().use { metadata ->
                metadata.setDataSource(video.file.absolutePath)
                if (metadata.extractMetadata(
                        if (video.audioOnly) MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO else MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO
                    ) != "yes" ||
                    (metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) <= 0
                ) {
                    throw IOException("Downloaded file is not a playable video")
                }
            }
        }

        if (job.destinationTreeUri != null) return@withContext FolderStorage(context).publish(job, video)

        val resolver = context.contentResolver
        val collection = when {
            video.subtitle -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            video.photo -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            video.audioOnly -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val name = MediaNaming.fileName(job, video)
        val baseFolder = when {
            video.subtitle -> "Download/SnapTok"
            video.photo -> "Pictures/SnapTok"
            video.audioOnly -> "Music/SnapTok"
            else -> "Movies/SnapTok"
        }
        val folder = MediaNaming.relativeMediaStorePath(baseFolder, MediaNaming.subfolder(job, video))

        // Stable name recovers publication after process death, including the window
        // between making the file visible and recording its URI in Room.
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(name, folder))
            if (Build.VERSION.SDK_INT >= 30) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        @Suppress("DEPRECATION")
        val queryUri = if (Build.VERSION.SDK_INT == 29) MediaStore.setIncludePending(collection) else collection
        resolver.query(queryUri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING), query, null)?.use { cursor ->
            var existingUri: String? = null
            while (cursor.moveToNext()) {
                val uri = Uri.withAppendedPath(collection, cursor.getLong(0).toString())
                if (cursor.getInt(1) == 0) {
                    if (resolver.matchesPublishedFile(uri, video.file)) {
                        existingUri = existingUri ?: uri.toString()
                    } else {
                        throw DestinationConflictException("A conflicting file already exists in the selected folder. Choose another folder and download again.")
                    }
                } else {
                    resolver.delete(uri, null, null)
                }
            }
            existingUri?.let { return@withContext PublishedFile(it, created = false) }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.TITLE, video.fileTitle ?: video.title)
            put(MediaStore.MediaColumns.MIME_TYPE, video.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create gallery entry")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                video.file.inputStream().use { it.copyTo(output) }
            } ?: throw IOException("Could not open gallery file")
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            PublishedFile(uri.toString(), created = true)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }.onFailure { error.addSuppressed(it) }
            throw error
        }
    }
}
