package app.snaptok.download

import android.content.Context
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.snaptok.SnapTokApplication
import app.snaptok.core.DownloadFailure
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadDao
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

private class PublicationCleanupException(cause: Exception) : IOException(
    "The download failed and some published files could not be removed. Restore folder access, then choose Delete partial files.", cause
)

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container get() = (applicationContext as SnapTokApplication).container
    private val jobId get() = inputData.getString("jobId").orEmpty()
    override suspend fun getForegroundInfo() = container.notifications.foreground(jobId)

    override suspend fun doWork(): Result = execute(container.dao, container.engine, container.publisher, foreground = true)

    // The same lifecycle is tested with fake extraction/publication; no live network in unit tests.
    internal suspend fun execute(
        dao: DownloadDao,
        engine: DownloadEngine,
        publisher: VideoPublisher,
        foreground: Boolean,
    ): Result {
        val job = dao.get(jobId) ?: return Result.failure()
        if (job.status in listOf(JobStatus.SAVED, JobStatus.CANCELLED, JobStatus.FAILED)) return Result.success()
        if (job.requestKey.startsWith("import:") || job.requestKey.startsWith("export:")) return Result.success()
        if (foreground) {
            val battery = applicationContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val status = battery?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = plugged != 0 && status in listOf(android.os.BatteryManager.BATTERY_STATUS_CHARGING, android.os.BatteryManager.BATTERY_STATUS_FULL)
            val metered = applicationContext.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
            if ((job.charging && !charging) || (job.unmetered && metered)) {
                dao.interrupted(jobId)
                return Result.retry()
            }
        }
        val directory = File(applicationContext.cacheDir, "staging/$jobId")
        val attempt = if (job.status == JobStatus.RETRYING) job.attempts + 1 else maxOf(1, job.attempts)
        return try {
            if (dao.start(jobId, attempt) == 0) return Result.success()
            if (foreground) setForeground(getForegroundInfo())
            container.notifications.clearFailure(jobId)
            var lastProgress = -1
            var lastUpdate = 0L
            val video = try {
                coroutineScope {
                    val progressScope = this
                    engine.download(job, directory) { progress ->
                        val now = System.currentTimeMillis()
                        if (progress != lastProgress && now - lastUpdate >= 1000) {
                            lastProgress = progress
                            lastUpdate = now
                            progressScope.launch(Dispatchers.IO) { dao.progress(jobId, progress) }
                            if (foreground) container.notifications.progress(jobId, progress)
                        }
                    }
                }
            } catch (error: TimeoutCancellationException) {
                throw IOException("Download timed out", error)
            }
            currentCoroutineContext().ensureActive()
            if (dao.saving(jobId) == 0) return Result.success()
            if (foreground) container.notifications.saving(jobId)
            // Finish publication or rollback even if WorkManager cancels during the copy.
            withContext(NonCancellable) {
                container.publication.withLock {
                    dao.metadata(jobId, video.creator, video.caption, video.sourceId)
                    val savedJobs = dao.all().filter { it.id != jobId && it.status == JobStatus.SAVED }
                    val sharedUris = savedJobs.flatMap { it.outputs().map { output -> output.uri } }.toSet()
                    val published = job.outputs().filter { it.uri !in sharedUris }.toMutableList()
                    try {
                        // Retry tracked partial outputs without deleting an existing Saved alias.
                        published.toList().forEach { output ->
                            publisher.remove(output.uri)
                            published.remove(output)
                            dao.outputs(jobId, encodeOutputs(published))
                        }
                        val assets = listOf(video.copy(extraOutputs = emptyList())) + video.extraOutputs
                        val skipDupes = container.preferences.snapshot().skipDuplicates
                        val duplicate = if (!skipDupes || video.sourceId.isBlank()) null else savedJobs.firstOrNull {
                            it.sourceId == video.sourceId &&
                                !it.requestKey.startsWith("export:") && it.itemIndex == job.itemIndex &&
                                it.qualityHeight == job.qualityHeight && it.audioOnly == job.audioOnly &&
                                it.destinationTreeUri == job.destinationTreeUri &&
                                it.photoMode == job.photoMode && it.slideSeconds == job.slideSeconds && it.slideMusic == job.slideMusic &&
                                it.container == job.container && it.audioFormat == job.audioFormat &&
                                it.outputs().let { outputs ->
                                    outputs.size == assets.size &&
                                        outputs.distinctBy { output -> output.uri }.size == outputs.size &&
                                        withContext(Dispatchers.IO) {
                                            outputs.indices.all { index ->
                                                val output = outputs[index]
                                                output.mimeType == assets[index].mimeType &&
                                                    applicationContext.contentResolver.matchesPublishedFile(
                                                        output.uri.toUri(), assets[index].file
                                                    )
                                            }
                                        }
                                }
                        }
                        val outputs = duplicate?.outputs() ?: assets.mapIndexed { index, asset ->
                            val target = if (assets.size == 1 && !asset.photo) job else job.copy(
                                id = "${job.id}-${(index + 1).toString().padStart(3, '0')}"
                            )
                            MediaOutput(publisher.publish(target, asset), asset.mimeType, asset.title).also { output ->
                                if (output.uri !in sharedUris) {
                                    published += output
                                    dao.outputs(jobId, encodeOutputs(published))
                                }
                            }
                        }
                        val uri = outputs.first().uri
                        val sub = MediaNaming.subfolder(job, video)
                        val subSuffix = if (sub != null) "/$sub" else ""
                        val destination = when {
                            job.destinationTreeUri != null -> if (sub != null) "${job.destinationLabel}/$sub" else job.destinationLabel
                            assets.any { it.photo } -> "Gallery · Pictures/SnapTok$subSuffix${if (assets.any { !it.photo && !it.subtitle }) " and Movies/SnapTok$subSuffix" else ""}"
                            job.audioOnly -> "Music · Music/SnapTok$subSuffix"
                            else -> "Gallery · Movies/SnapTok$subSuffix"
                        }
                        check(dao.savedOutputs(jobId, video.title, uri, encodeOutputs(outputs), destination) == 1) {
                            "The download receipt could not be saved"
                        }
                        if (foreground) runCatching { container.notifications.completed(jobId, video.title, uri, destination) }
                    } catch (error: Exception) {
                        published.toList().asReversed().forEach { output ->
                            try {
                                publisher.remove(output.uri)
                                published.remove(output)
                            } catch (cleanup: Exception) {
                                if (cleanup !== error) error.addSuppressed(cleanup)
                            }
                        }
                        dao.outputs(jobId, encodeOutputs(published))
                        if (published.isNotEmpty()) throw PublicationCleanupException(error)
                        throw error
                    }
                }
            }
            withContext(Dispatchers.IO) { directory.deleteRecursively() }
            Result.success()
        } catch (error: CancellationException) {
            withContext(NonCancellable) { dao.interrupted(jobId) }
            throw error
        } catch (error: Exception) {
            val failure = if (error is PublicationCleanupException) {
                DownloadFailure(error.message!!, false)
            } else {
                FailurePolicy.classify(error, engine.isStale())
            }
            val retry = FailurePolicy.shouldRetry(failure, attempt - 1)
            dao.failed(jobId, if (retry) JobStatus.RETRYING else JobStatus.FAILED, failure.message)
            if (retry) Result.retry() else {
                if (foreground) runCatching { container.notifications.failed(jobId, failure.message) }
                Result.success()
            }
        }
    }
}
