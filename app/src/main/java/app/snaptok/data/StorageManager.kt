package app.snaptok.data

import android.content.Context
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.snaptok.download.GalleryPublisher
import app.snaptok.download.VideoPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The rows and files a delete prompt covers, as they were when it opened. */
data class DeleteRequest(val targets: List<DownloadJob>, val bulk: Boolean)

class DownloadChangedException : IllegalStateException("This download changed after the delete prompt opened.")

internal fun DownloadJob.canDelete() = status in listOf(JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)

internal fun DownloadJob.hasSameFilesAs(other: DownloadJob) =
    id == other.id && status == other.status && outputs().map { it.uri } == other.outputs().map { it.uri }

data class StorageSummary(val savedBytes: Long, val temporaryBytes: Long, val freeBytes: Long)
class StorageManager(private val context: Context, private val dao: DownloadDao, private val publisher: VideoPublisher = GalleryPublisher(context)) {
    suspend fun summary(): StorageSummary = withContext(Dispatchers.IO) {
        val uris = dao.outputRefs().flatMap { it.outputs().map { output -> output.uri } }.distinct()
        val bytes = uris.sumOf { value -> runCatching {
            context.contentResolver.query(value.toUri(), arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
        }.getOrDefault(0L) }
        @Suppress("UsableSpace")
        val freeBytes = context.cacheDir.usableSpace
        val dirBytes = listOf("staging", "app-updates", app.snaptok.security.CookieVault.VAULT_TMP_DIR).sumOf { sub ->
            java.io.File(context.cacheDir, sub).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
        val exportBytes = context.cacheDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("export-") }
            .sumOf { it.length() }
        StorageSummary(bytes, dirBytes + exportBytes, freeBytes)
    }
    /** Deletes only what [job] recorded: if its status or files have changed since, nothing is touched. */
    suspend fun delete(job: DownloadJob): Unit = withContext(Dispatchers.IO) {
        val current = dao.get(job.id) ?: return@withContext
        if (!current.hasSameFilesAs(job)) throw DownloadChangedException()
        require(current.canDelete()) { "Only finished downloads can be deleted." }
        val outputs = current.outputs()
        if (outputs.isEmpty()) {
            dao.removeFinished(current.id)
            return@withContext
        }
        val remaining = outputs.toMutableList()
        outputs.forEach { output ->
            publisher.remove(output.uri)
            remaining.remove(output)
            if (current.status != JobStatus.SAVED) dao.outputs(current.id, encodeOutputs(remaining))
        }
        // Aliases that point to the same file must not retain a misleading Saved entry.
        val uris = outputs.map { it.uri }.toSet()
        dao.outputRefs().filter { it.outputs().any { output -> output.uri in uris } }.forEach { alias ->
            if (alias.status == JobStatus.SAVED) dao.removeFinished(alias.id)
            else if (alias.status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
                dao.outputs(alias.id, encodeOutputs(alias.outputs().filter { it.uri !in uris }))
                dao.removeFinished(alias.id)
            }
        }
        dao.removeFinished(current.id)
    }

    companion object {
        internal fun cleanOrphanedExports(
            cacheDir: java.io.File,
            minAgeMs: Long = 0L,
            nowMs: Long = System.currentTimeMillis(),
        ): Long {
            var cleared = 0L
            cacheDir.listFiles().orEmpty()
                .filter { file ->
                    file.isFile && file.name.startsWith("export-") &&
                        (minAgeMs <= 0L || (nowMs - file.lastModified()) >= minAgeMs)
                }
                .forEach { file ->
                    val length = file.length()
                    if (file.delete()) cleared += length
                }
            return cleared
        }
    }
}
