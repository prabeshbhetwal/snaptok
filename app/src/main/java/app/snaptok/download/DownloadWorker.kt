package app.snaptok.download

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.snaptok.SnapTokApplication
import app.snaptok.core.DownloadFailure
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadDao
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobAttempts
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import app.snaptok.data.outputsWithPlaces
import app.snaptok.data.replaces
import app.snaptok.data.sameItem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

private class PublicationCleanupException(cause: Exception, keptEarlierFiles: Boolean) : IOException(
    // Deleting this entry's files would also delete the earlier ones, so only suggest it when there are none.
    if (keptEarlierFiles) "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry."
    else "The download failed and some published files could not be removed. Restore folder access, then choose Delete partial files.", cause
)

internal fun isForegroundPromotionBlocked(error: Throwable): Boolean =
    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error is ForegroundServiceStartNotAllowedException) ||
        error is IllegalStateException ||
        error is SecurityException

/** The same file can be recorded under different MediaStore volume names or folder grants. */
internal fun savedFileKey(uri: String): String {
    val value = uri.toUri()
    if (value.authority == MediaStore.AUTHORITY) return "media:${value.lastPathSegment}"
    val documentId = runCatching { DocumentsContract.getDocumentId(value) }.getOrNull() ?: return uri
    return "${value.authority}:$documentId"
}

private const val MAX_REPLACEMENT_NAMES = 20

/**
 * Publishes under the job's stable name. A file kept from an earlier save may still hold that name,
 * so its replacement takes the next stable one, which a restarted attempt will find again.
 */
private suspend fun VideoPublisher.publishBeside(job: DownloadJob, suffix: String, asset: DownloadedVideo, replacing: Boolean): PublishedFile {
    var revision = 0
    while (true) {
        val id = if (revision == 0) job.id else "${job.id}-r$revision"
        try {
            return publishFile(job.copy(id = id + suffix), asset)
        } catch (conflict: DestinationConflictException) {
            if (!replacing || ++revision > MAX_REPLACEMENT_NAMES) throw conflict
        }
    }
}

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
        promoteForeground: suspend () -> Unit = { setForeground(getForegroundInfo()) },
        // WorkManager keeps this ID when it resumes a request; Retry creates a new one.
        stagingDirectory: File = File(applicationContext.cacheDir, "staging/$jobId/$id"),
        attempts: JobAttempts = container.queue.attempts,
    ): Result {
        val run = attempts.begin(jobId)
        return try {
            executeAttempt(dao, engine, publisher, foreground, promoteForeground, stagingDirectory, attempts, run)
        } finally {
            attempts.end(run)
        }
    }

    private suspend fun executeAttempt(
        dao: DownloadDao,
        engine: DownloadEngine,
        publisher: VideoPublisher,
        foreground: Boolean,
        promoteForeground: suspend () -> Unit,
        directory: File,
        attempts: JobAttempts,
        run: JobAttempts.Attempt,
    ): Result {
        val job = dao.get(jobId) ?: return Result.failure()
        if (job.status in listOf(JobStatus.SAVED, JobStatus.CANCELLED, JobStatus.FAILED)) return Result.success()
        if (job.requestKey.startsWith("import:") || job.requestKey.startsWith("export:")) return Result.success()
        if (foreground) {
            val battery = applicationContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val status = battery?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = plugged != 0 && status in listOf(android.os.BatteryManager.BATTERY_STATUS_CHARGING, android.os.BatteryManager.BATTERY_STATUS_FULL)
            val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
            val metered = connectivity?.let { cm ->
                val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                if (caps != null) !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                else cm.isActiveNetworkMetered
            } ?: false
            if ((job.charging && !charging) || (job.unmetered && metered)) {
                attempts.ifCurrent(run) { dao.interrupted(jobId) }
                return Result.retry()
            }
        }
        val attempt = if (job.status == JobStatus.RETRYING) job.attempts + 1 else maxOf(1, job.attempts)
        var promotedForeground = false
        return try {
            if ((attempts.ifCurrent(run) { dao.start(jobId, attempt) } ?: 0) == 0) return Result.success()
            if (foreground) {
                try {
                    promoteForeground()
                    promotedForeground = true
                } catch (error: Exception) {
                    if (error is CancellationException || !isForegroundPromotionBlocked(error)) throw error
                    // Android 12+/15 can reject FGS promotion (e.g. after the 6h dataSync quota).
                    // Continue smoothly as a standard WorkManager job while still posting progress notifications.
                }
            }
            container.notifications.clearFailure(jobId)
            var lastProgress = -1
            var lastUpdate = 0L
            val progressUpdates = MutableStateFlow<Int?>(null)
            val video = try {
                coroutineScope {
                    val writer = launch(Dispatchers.IO) {
                        progressUpdates.filterNotNull().collect { value ->
                            attempts.ifCurrent(run) { dao.progress(jobId, value) }
                        }
                    }
                    try {
                        engine.download(job, directory) { progress ->
                            val clamped = progress.coerceIn(0, 100)
                            val now = System.currentTimeMillis()
                            if (clamped != lastProgress && (now - lastUpdate >= 1000 || clamped == 100)) {
                                lastProgress = clamped
                                lastUpdate = now
                                progressUpdates.value = clamped
                                if (foreground && run.current) container.notifications.progress(jobId, clamped)
                            }
                        }
                    } finally {
                        writer.cancel()
                    }
                }
            } catch (error: TimeoutCancellationException) {
                throw IOException("Download timed out", error)
            }
            currentCoroutineContext().ensureActive()
            video.incomplete?.let { post ->
                // Try again for the missing items first. Publish the rest only once no attempt is left.
                if (FailurePolicy.shouldRetry(FailurePolicy.classify(post.cause, engine.isStale()), attempt - 1)) throw post.cause
            }
            // A job that is Saving cannot be cancelled or queued again, so this attempt owns it from here.
            if ((attempts.ifCurrent(run) { dao.saving(jobId) } ?: 0) == 0) {
                withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
                return Result.success()
            }
            if (foreground) container.notifications.saving(jobId)
            // Finish publication or rollback even if WorkManager cancels during the copy.
            withContext(NonCancellable) {
                container.publication.withLock {
                    dao.get(jobId)?.takeIf { it.sourceId != video.sourceId }?.let { earlier ->
                        // Files recorded without a place belong to the post on record, which is about to change.
                        val placed = earlier.outputsWithPlaces()
                        if (placed != earlier.outputs()) dao.outputs(jobId, encodeOutputs(placed))
                    }
                    dao.metadata(jobId, video.creator, video.caption, video.sourceId)
                    // Another entry may need these files whatever its status, including a failed or queued repair.
                    val sharedFiles = dao.outputRefsExcept(jobId)
                        .flatMap { it.outputs().map { output -> savedFileKey(output.uri) } }
                        .toSet()
                    // Files from an earlier save stay in place and on record until their replacements are Saved.
                    val recorded = dao.get(jobId)
                    val previous = recorded?.outputs().orEmpty()
                    val previousFiles = previous.map { savedFileKey(it.uri) }.toSet()
                    val published = mutableListOf<MediaOutput>()
                    val superseded = try {
                        val assets = listOf(video.copy(extraOutputs = emptyList())) + video.extraOutputs
                        val skipDupes = container.preferences.snapshot().skipDuplicates
                        val duplicateCandidates = if (!skipDupes || video.sourceId.isBlank() || video.incomplete != null) {
                            emptyList()
                        } else {
                            dao.savedBySourceId(jobId, video.sourceId)
                        }
                        val duplicate = duplicateCandidates.firstOrNull {
                            !it.requestKey.startsWith("export:") && sameItem(it.itemIndex, job.itemIndex) &&
                                it.qualityHeight == job.qualityHeight && it.audioOnly == job.audioOnly &&
                                it.destinationTreeUri == job.destinationTreeUri &&
                                it.photoMode == job.photoMode && it.slideSeconds == job.slideSeconds && it.slideMusic == job.slideMusic &&
                                it.container == job.container && it.audioFormat == job.audioFormat &&
                                it.outputs().filterNot(MediaOutput::kept).let { outputs ->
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
                        val saved = duplicate?.outputs()?.filterNot(MediaOutput::kept)?.mapIndexed { index, output ->
                            output.copy(place = assets[index].place)
                        } ?: assets.mapIndexed { index, asset ->
                            // An item is named after its place in the post, so it keeps its name when others are missing.
                            val suffix = if (assets.size == 1 && !asset.photo && asset.position == null) ""
                                else "-${(asset.position ?: (index + 1)).toString().padStart(3, '0')}"
                            val (uri, created) = publisher.publishBeside(job, suffix, asset, replacing = previous.isNotEmpty())
                            MediaOutput(uri, asset.mimeType, asset.title, place = asset.place).also { output ->
                                val file = savedFileKey(output.uri)
                                if (created && file !in sharedFiles && file !in previousFiles) {
                                    published += output.copy(unfinished = true)
                                    dao.outputs(jobId, encodeOutputs(previous + published))
                                }
                            }
                        }
                        video.incomplete?.let { post ->
                            // This post can never pass for Saved: the new files stay marked as unfinished, and files from
                            // an earlier save stay beside them.
                            dao.failed(jobId, JobStatus.FAILED, post.message)
                            if (foreground) runCatching { container.notifications.failed(jobId, post.message) }
                            return@withLock
                        }
                        val current = saved.map { savedFileKey(it.uri) }.toSet()
                        val (replaced, others) = recorded?.outputsWithPlaces().orEmpty()
                            .filter { savedFileKey(it.uri) !in current }
                            .partition { earlier -> saved.any { it.replaces(earlier) } }
                        // The source may no longer have the other items, so their files stay in this entry.
                        val kept = others.filterNot { publisher.isMissing(it.uri) }.map { it.copy(unfinished = false, kept = true) }
                        val uri = saved.first().uri
                        val sub = MediaNaming.subfolder(job, video)
                        val subSuffix = if (sub != null) "/$sub" else ""
                        val destination = when {
                            job.destinationTreeUri != null -> if (sub != null) "${job.destinationLabel}/$sub" else job.destinationLabel
                            assets.any { it.photo } -> "Gallery · Pictures/SnapTok$subSuffix${if (assets.any { !it.photo && !it.subtitle }) " and Movies/SnapTok$subSuffix" else ""}"
                            job.audioOnly -> "Music · Music/SnapTok$subSuffix"
                            else -> "Gallery · Movies/SnapTok$subSuffix"
                        }
                        check(dao.savedOutputs(jobId, video.title, uri, encodeOutputs(saved + kept), destination) == 1) {
                            "The download receipt could not be saved"
                        }
                        if (foreground) runCatching { container.notifications.completed(jobId, video.title, uri, destination) }
                        replaced
                    } catch (error: Exception) {
                        published.toList().asReversed().forEach { output ->
                            try {
                                publisher.remove(output.uri)
                                published.remove(output)
                            } catch (cleanup: Exception) {
                                if (cleanup !== error) error.addSuppressed(cleanup)
                            }
                        }
                        dao.outputs(jobId, encodeOutputs(previous + published))
                        if (published.isNotEmpty()) throw PublicationCleanupException(error, previous.any { !it.unfinished })
                        throw error
                    }
                    // The replacements are Saved, so a leftover that cannot be removed must not undo them.
                    superseded.filter { savedFileKey(it.uri) !in sharedFiles }.forEach { output ->
                        try { publisher.remove(output.uri) } catch (_: Exception) { }
                    }
                }
            }
            withContext(Dispatchers.IO) { directory.deleteRecursively() }
            Result.success()
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                val status = attempts.ifCurrent(run) {
                    dao.interrupted(jobId)
                    dao.get(jobId)?.status
                }
                // Keep fragments only for work that WorkManager will resume; a cancelled or replaced attempt never does.
                if (status != JobStatus.QUEUED && status != JobStatus.RETRYING) {
                    withContext(Dispatchers.IO) { directory.deleteRecursively() }
                }
            }
            throw error
        } catch (error: Exception) {
            val failure = if (error is PublicationCleanupException) {
                DownloadFailure(error.message!!, false)
            } else {
                FailurePolicy.classify(error, engine.isStale())
            }
            val retry = FailurePolicy.shouldRetry(failure, attempt - 1)
            val recorded = attempts.ifCurrent(run) {
                dao.failed(jobId, if (retry) JobStatus.RETRYING else JobStatus.FAILED, failure.message)
                if (foreground && !retry) runCatching { container.notifications.failed(jobId, failure.message) }
                true
            } ?: false
            if (retry && recorded) Result.retry() else {
                withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
                Result.success()
            }
        } finally {
            if (foreground && !promotedForeground && run.current) {
                runCatching { container.notifications.clearProgress(jobId) }
            }
        }
    }
}
