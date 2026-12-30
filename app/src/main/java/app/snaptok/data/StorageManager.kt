package app.snaptok.data

import android.content.Context
import app.snaptok.download.GalleryPublisher
import app.snaptok.download.VideoPublisher
import app.snaptok.download.savedFileKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal const val INTERRUPTED_DELETE_ADVICE =
    "Deletion stopped after removing some files. The remaining files are still on your device. Restore folder access, then delete the rest or retry to download again."
internal const val INTERRUPTED_PARTIAL_DELETE_ADVICE =
    "Deletion stopped after removing some partial files. Restore folder access, then delete the remaining partial files or retry."
internal const val INTERRUPTED_UNRETRYABLE_DELETE_ADVICE =
    "Deletion stopped after removing some files. The remaining files are still on your device. Restore folder access, then delete the rest."

/** The rows and files a delete prompt covers, as they were when it opened. */
data class DeleteRequest(val targets: List<DownloadJob>, val bulk: Boolean)

/** Entries deleted and left alone, distinct files kept for other entries, and one error per entry that could not be deleted. */
class DeleteOutcome(val deleted: Int, val changed: Int, val keptFiles: Int, val errors: List<Exception>)

class DownloadChangedException : IllegalStateException("This download changed after the delete prompt opened.")

class EntryStillListedException : IllegalStateException("The files were deleted, but the Library entry could not be removed.")

internal fun DownloadJob.canDelete() = status in listOf(JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)

internal fun DownloadJob.hasSameFilesAs(other: DownloadJob) =
    id == other.id && status == other.status &&
        outputs().map { it.uri to it.unfinished } == other.outputs().map { it.uri to it.unfinished }

data class StorageSummary(val savedBytes: Long, val temporaryBytes: Long, val freeBytes: Long)
class StorageManager(
    private val context: Context,
    private val dao: DownloadDao,
    private val queue: DownloadQueue,
    private val publisher: VideoPublisher = GalleryPublisher(context),
) {
    suspend fun summary(): StorageSummary = withContext(Dispatchers.IO) {
        val uris = dao.outputRefs().flatMap { it.outputs().map { output -> output.uri } }.distinct()
        val bytes = context.contentResolver.fileStats(uris).values.sumOf { it.sizeBytes ?: 0L }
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
     * Call under the publication lock. Each entry is checked again right before its files are deleted and cannot be queued
     * until it is gone, so one whose status or files changed since [targets] were confirmed is left alone.
     * A file is only deleted when no other entry uses it, so the last confirmed entry sharing one deletes it.
     */
    suspend fun deleteAll(targets: List<DownloadJob>): DeleteOutcome = deleteAll(targets, partialOnly = false)

    private suspend fun deleteAll(targets: List<DownloadJob>, partialOnly: Boolean): DeleteOutcome = withContext(Dispatchers.IO) {
        // Only publishing adds files to an entry, and the publication lock keeps that out until this is done.
        val users = HashMap<String, MutableSet<String>>()
        for (row in dao.outputRefs()) {
            for (uri in row.outputs().map { it.uri } + listOfNotNull(row.mediaUri)) users.getOrPut(savedFileKey(uri)) { HashSet() } += row.id
        }
        var deleted = 0
        var changed = 0
        val removed = HashSet<String>()
        val kept = HashSet<String>()
        val errors = mutableListOf<Exception>()
        for (target in targets.distinctBy { it.id }) {
            try {
                val confirmed = queue.removing(target.id) { current ->
                    if (current == null || !current.canDelete() || !current.hasSameFilesAs(target)) return@removing false
                    deleteEntry(current, partialOnly, users, removed, kept)
                    true
                }
                if (confirmed) deleted++ else changed++
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors += error
            }
        }
        DeleteOutcome(deleted, changed, (kept - removed).size, errors)
    }

    /** [users] maps each file to the entries that list it, and is kept up to date as entries let go of their files. */
    private suspend fun deleteEntry(
        current: DownloadJob, partialOnly: Boolean, users: Map<String, MutableSet<String>>, removed: MutableSet<String>, kept: MutableSet<String>,
    ) {
        val finished = if (partialOnly) current.outputs() - current.unfinishedOutputs().toSet() else emptyList()
        val finishedFiles = finished.mapTo(HashSet()) { savedFileKey(it.uri) }
        val files = current.outputs().map { it.uri }.distinctBy(::savedFileKey).filter { savedFileKey(it) !in finishedFiles }
        val shared = files.map(::savedFileKey).filterTo(HashSet()) { key -> users[key].orEmpty().any { it != current.id } }
        val remaining = current.outputs().toMutableList()
        // Persist intent before touching storage. Process death cannot turn a smaller receipt into a complete save.
        val deleting = current.status == JobStatus.SAVED && files.any { savedFileKey(it) !in shared }
        if (deleting && dao.beginDeletion(current.id, encodeOutputs(remaining)) != 1) throw DownloadChangedException()
        var deletedAny = false
        try {
            for (uri in files) {
                val key = savedFileKey(uri)
                if (key in shared) continue
                publisher.remove(uri)
                deletedAny = true
                removed += key
                users[key]?.remove(current.id)
                remaining.removeAll { savedFileKey(it.uri) == key }
                dao.remainingOutputs(current.id, encodeOutputs(remaining), null)
            }
            if ((deleting || current.status != JobStatus.SAVED) && remaining != finished) {
                dao.outputs(current.id, encodeOutputs(finished))
            }
            if (finished.isEmpty() && dao.removeFinished(current.id) == 0 && dao.get(current.id) != null) {
                throw EntryStillListedException()
            }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                try {
                    if (deleting && !deletedAny) dao.abortDeletion(current.id, current.outputsJson)
                    else if (deletedAny && !partialOnly) {
                        dao.deleteInterrupted(current.id, encodeOutputs(remaining), interruptedDeleteAdvice(current, remaining))
                    }
                } catch (recording: Exception) {
                    if (recording !== error) error.addSuppressed(recording)
                }
            }
            throw error
        }
        shared.forEach { users[it]?.remove(current.id) }
        kept += shared
    }

    private fun interruptedDeleteAdvice(job: DownloadJob, remaining: List<MediaOutput>): String = when {
        job.requestKey.startsWith("export:") || job.requestKey.startsWith("import:") || job.url == "snaptok:import" ->
            INTERRUPTED_UNRETRYABLE_DELETE_ADVICE
        remaining.all { it.unfinished } -> INTERRUPTED_PARTIAL_DELETE_ADVICE
        else -> INTERRUPTED_DELETE_ADVICE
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
