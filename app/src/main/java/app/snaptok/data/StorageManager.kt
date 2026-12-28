package app.snaptok.data

import android.content.Context
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.snaptok.download.GalleryPublisher
import app.snaptok.download.VideoPublisher
import app.snaptok.download.savedFileKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The rows and files a delete prompt covers, as they were when it opened. */
data class DeleteRequest(val targets: List<DownloadJob>, val bulk: Boolean)

/** Entries deleted and left alone, distinct files kept for other entries, and one error per entry that could not be deleted. */
class DeleteOutcome(val deleted: Int, val changed: Int, val keptFiles: Int, val errors: List<Exception>)

class DownloadChangedException : IllegalStateException("This download changed after the delete prompt opened.")

internal fun DownloadJob.canDelete() = status in listOf(JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)

internal fun DownloadJob.hasSameFilesAs(other: DownloadJob) =
    id == other.id && status == other.status &&
        outputs().map { it.uri to it.unfinished } == other.outputs().map { it.uri to it.unfinished }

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
    /** Deletes one confirmed entry and returns how many of its files were kept because another entry uses them. */
    suspend fun delete(job: DownloadJob): Int = deleteOne(job, partialOnly = false)

    /**
     * Deletes only the unfinished files of one confirmed entry, which stays in the Library if it has any others.
     * Returns how many files were kept because another entry uses them.
     */
    suspend fun deletePartial(job: DownloadJob): Int {
        require(job.unfinishedOutputs().isNotEmpty()) { "This download has no partial files." }
        return deleteOne(job, partialOnly = true)
    }

    private suspend fun deleteOne(job: DownloadJob, partialOnly: Boolean): Int {
        val outcome = deleteAll(listOf(job), partialOnly)
        if (outcome.changed > 0) throw DownloadChangedException()
        outcome.errors.firstOrNull()?.let { throw it }
        return outcome.keptFiles
    }

    /**
     * Call under the publication lock. Entries whose status or files changed since [targets] were confirmed are left alone,
     * and a file is only deleted when no entry outside the unchanged targets uses it.
     */
    suspend fun deleteAll(targets: List<DownloadJob>): DeleteOutcome = deleteAll(targets, partialOnly = false)

    private suspend fun deleteAll(targets: List<DownloadJob>, partialOnly: Boolean): DeleteOutcome = withContext(Dispatchers.IO) {
        val rows = dao.all().associateBy { it.id }
        val requested = targets.distinctBy { it.id }
        val confirmed = requested.mapNotNull { target -> rows[target.id]?.takeIf { it.canDelete() && it.hasSameFilesAs(target) } }
        val confirmedIds = confirmed.mapTo(HashSet()) { it.id }
        val usedElsewhere = rows.values.filter { it.id !in confirmedIds }
            .flatMapTo(HashSet()) { row -> (row.outputs().map { it.uri } + listOfNotNull(row.mediaUri)).map(::savedFileKey) }
        val removed = HashSet<String>()
        val kept = HashSet<String>()
        val errors = mutableListOf<Exception>()
        for (current in confirmed) {
            try {
                val finished = if (partialOnly) current.outputs() - current.unfinishedOutputs().toSet() else emptyList()
                val finishedFiles = finished.mapTo(HashSet()) { savedFileKey(it.uri) }
                val uris = current.outputs().map { it.uri }.distinctBy(::savedFileKey).filter { savedFileKey(it) !in finishedFiles }
                val remaining = current.outputs().toMutableList()
                for (uri in uris) {
                    val key = savedFileKey(uri)
                    if (key in usedElsewhere) continue
                    if (key !in removed) {
                        publisher.remove(uri)
                        removed += key
                    }
                    remaining.removeAll { savedFileKey(it.uri) == key }
                    if (current.status != JobStatus.SAVED) dao.outputs(current.id, encodeOutputs(remaining))
                }
                // An unsaved entry can only be removed once it lists no files, including any kept for other entries.
                if (current.status != JobStatus.SAVED && remaining != finished) dao.outputs(current.id, encodeOutputs(finished))
                if (finished.isEmpty()) dao.removeFinished(current.id)
                kept += uris.map(::savedFileKey).filter { it in usedElsewhere }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors += error
            }
        }
        DeleteOutcome(confirmed.size - errors.size, requested.size - confirmed.size, kept.size, errors)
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
