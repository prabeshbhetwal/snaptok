package app.snaptok.download

import android.content.Context
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.exportCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One local export at a time. The request id is also the receipt id across process restarts. */
class MediaExportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as SnapTokApplication).container
        val source = inputData.getString("source") ?: return Result.failure()
        val start = inputData.getLong("start", -1)
        val end = inputData.getLong("end", -1).takeUnless { it == -1L }
        val audio = inputData.getBoolean("audio", false)
        val outputId = id.toString()
        val file = File(applicationContext.cacheDir, "export-$outputId.${if (audio) "m4a" else "mp4"}")
        val dao = container.dao
        fun failure(message: String) = Result.failure(workDataOf("message" to message))
        fun matches(job: DownloadJob?) = job?.status == JobStatus.SAVED && job.mediaUri != null &&
            job.mediaUri == inputData.getString("uri") && job.destinationTreeUri == inputData.getString("folder")

        return container.exportLock.withLock {
            try {
                dao.get(outputId)?.let { existing ->
                    return@withLock if (existing.status == JobStatus.SAVED) Result.success()
                    else failure(existing.error ?: "Check the earlier export in Library.")
                }
                val original = dao.get(source)
                if (!matches(original)) return@withLock failure(SOURCE_CHANGED)
                val job = requireNotNull(original)
                val copy = job.exportCopy(outputId, audio)
                try {
                    setForeground(container.notifications.exportForeground(outputId, source))
                } catch (error: Exception) {
                    if (error is CancellationException || !isForegroundPromotionBlocked(error)) throw error
                }
                withContext(Dispatchers.IO) { if (file.exists()) check(file.delete()) }
                var last = -1
                MediaTools.export(applicationContext, requireNotNull(job.mediaUri).toUri(), file, start, end, audio) { percent ->
                    if (percent != last && !isStopped) {
                        last = percent
                        setProgressAsync(workDataOf("percent" to percent))
                    }
                }
                currentCoroutineContext().ensureActive()
                container.publication.withLock publish@{
                    if (!matches(dao.get(source))) return@publish failure(SOURCE_CHANGED)
                    withContext(NonCancellable) {
                        val uri = container.publisher.publishExport(dao, copy, DownloadedVideo(file, copy.title, audioOnly = audio))
                        runCatching { container.notifications.completed(copy.id, copy.title, uri, copy.destinationLabel) }
                        Result.success()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ExportCleanupException) {
                failure(requireNotNull(error.message))
            } catch (_: Exception) {
                failure("Could not export this media. Check its time range, audio track and saved folder.")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            }
        }
    }

    companion object {
        const val NAME = "snaptok-media-export"
        const val SOURCE_CHANGED = "The original file changed. Open it in Library and choose a new range."

        internal suspend fun enqueue(
            context: Context, job: DownloadJob, start: Long, end: Long?, audio: Boolean,
        ): UUID = withContext(Dispatchers.IO) {
            require(job.status == JobStatus.SAVED && job.mediaUri != null)
            require(start >= 0 && (end == null || end > start))
            val work = WorkManager.getInstance(context)
            val request = OneTimeWorkRequestBuilder<MediaExportWorker>()
                .setInputData(workDataOf("source" to job.id, "uri" to job.mediaUri, "folder" to job.destinationTreeUri,
                    "start" to start, "end" to (end ?: -1L), "audio" to audio))
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            work.enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request).result.get()
            check(work.getWorkInfoById(request.id).get() != null) { "An export is already in progress." }
            request.id
        }
    }
}
