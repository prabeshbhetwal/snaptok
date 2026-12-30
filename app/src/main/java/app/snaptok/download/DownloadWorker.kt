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
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadDao
import app.snaptok.data.DownloadJob
import app.snaptok.data.sameSourceItem
import app.snaptok.data.JobAttempts
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import app.snaptok.data.outputsWithPlaces
import app.snaptok.data.sameItem
import kotlinx.coroutines.*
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
private suspend fun VideoPublisher.publishBeside(
    job: DownloadJob, suffix: String, asset: DownloadedVideo, replacing: Boolean, claimed: Set<String>,
): PublishedFile {
    var revision = 0
    while (true) {
        val id = if (revision == 0) job.id else "${job.id}-r$revision"
        try {
            val published = publishFile(job.copy(id = id + suffix), asset)
            if (savedFileKey(published.uri) !in claimed) return published
            throw DestinationConflictException("The destination returned the same file for two items.")
        } catch (conflict: DestinationConflictException) {
            if (!replacing || ++revision > MAX_REPLACEMENT_NAMES) throw conflict
        }
    }
}

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val container get() = (applicationContext as SnapTokApplication).container
    private val jobId get() = inputData.getString("jobId").orEmpty()
    override suspend fun getForegroundInfo() = container.notifications.foreground(jobId, id.toString())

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
    ): Result = engine.withDownloadPermit {
        // Waiting for a slot must not mark a job as Downloading or start its foreground service.
        val run = attempts.begin(jobId)
        try {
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
            val video = try {
                engine.download(job, directory) { progress ->
                    val clamped = progress.coerceIn(0, 100)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (clamped != lastProgress && (lastProgress < 0 || now - lastUpdate >= 1000 || clamped == 100)) {
                        lastProgress = clamped
                        lastUpdate = now
                        if (foreground && run.current) container.notifications.progress(jobId, clamped, id.toString())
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
            if (foreground) container.notifications.saving(jobId, id.toString())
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
                    val previousWithPlaces = recorded?.outputsWithPlaces().orEmpty()
                    val previousFiles = previous.map { savedFileKey(it.uri) }.toSet()
                    val published = mutableListOf<MediaOutput>()
                    val publishedFiles = mutableSetOf<String>()
                    try {
                        val assets = listOf(video.copy(extraOutputs = emptyList())) + video.extraOutputs
                        // Reserve each item's own match first. Two identical photos must still get distinct files.
                        val claimed = mutableSetOf<String>()
                        val reusablePrevious = arrayOfNulls<MediaOutput>(assets.size)
                        if (previousWithPlaces.isNotEmpty()) withContext(Dispatchers.IO) {
                            val candidates = previousWithPlaces.sortedBy { it.kept || it.unfinished }
                            for (sameItem in listOf(true, false)) for ((index, asset) in assets.withIndex()) {
                                if (reusablePrevious[index] != null) continue
                                val target = MediaOutput("", asset.mimeType, asset.title, place = asset.place)
                                val match = candidates.firstOrNull {
                                    it.mimeType == asset.mimeType && savedFileKey(it.uri) !in claimed &&
                                        target.sameSourceItem(it) == sameItem &&
                                        applicationContext.contentResolver.matchesPublishedFile(it.uri.toUri(), asset.file)
                                } ?: continue
                                claimed += savedFileKey(match.uri)
                                reusablePrevious[index] = match
                            }
                        }
                        val skipDupes = container.preferences.snapshot().skipDuplicates
                        val duplicateCandidates = if (reusablePrevious.any { it != null } || !skipDupes || video.sourceId.isBlank() || video.incomplete != null) {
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
                                        outputs.distinctBy { output -> savedFileKey(output.uri) }.size == outputs.size &&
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
                            val reused = reusablePrevious[index]
                            if (reused != null) {
                                MediaOutput(reused.uri, asset.mimeType, asset.title, place = asset.place)
                            } else {
                                // An item is named after its place in the post, so it keeps its name when others are missing.
                                val suffix = if (assets.size == 1 && !asset.photo && asset.position == null) ""
                                    else "-${(asset.position ?: (index + 1)).toString().padStart(3, '0')}"
                                val (uri, created) = publisher.publishBeside(job, suffix, asset, previous.isNotEmpty(), claimed)
                                claimed += savedFileKey(uri)
                                MediaOutput(uri, asset.mimeType, asset.title, place = asset.place).also { output ->
                                    val file = savedFileKey(output.uri)
                                    if (created && file !in sharedFiles && file !in previousFiles && publishedFiles.add(file)) {
                                        published += output.copy(unfinished = true)
                                        dao.outputs(jobId, encodeOutputs(previous + published))
                                    }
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
                        // Even a file from an incomplete album may have been edited since it became visible.
                        val kept = previousWithPlaces.filterNot { savedFileKey(it.uri) in current || publisher.isMissing(it.uri) }
                            .map { it.copy(unfinished = false, kept = true) }
                        val uri = saved.first().uri
                        val sub = MediaNaming.subfolder(job, video)
                        val previousSub = MediaNaming.subfolder(job, DownloadedVideo(video.file, job.title, creator = job.creator))
                        val subSuffix = if (sub != null) "/$sub" else ""
                        val destination = when {
                            job.destinationTreeUri != null -> FolderStorage(applicationContext).displayDestinationLabel(
                                treeUri = job.destinationTreeUri,
                                storedLabel = job.destinationLabel,
                                subfolder = sub,
                                previousSubfolder = previousSub,
                            )
                            assets.any { it.photo } -> "Gallery · Pictures/SnapTok$subSuffix${if (assets.any { !it.photo && !it.subtitle }) " and Movies/SnapTok$subSuffix" else ""}"
                            job.audioOnly -> "Music · Music/SnapTok$subSuffix"
                            else -> "Gallery · Movies/SnapTok$subSuffix"
                        }
                        check(dao.savedOutputs(jobId, video.title, uri, encodeOutputs(saved + kept), destination) == 1) {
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
                        dao.outputs(jobId, encodeOutputs(previous + published))
                        if (published.isNotEmpty()) throw PublicationCleanupException(error, previous.any { !it.unfinished })
                        throw error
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
                dao.failed(jobId, if (retry) JobStatus.RETRYING else JobStatus.FAILED, failure.message,
                    DownloadDiagnostics.failureDetail(error, failure.retryable))
                if (foreground && !retry) runCatching {
                    container.notifications.failed(jobId, failure.message, id.toString().takeIf { failure.retryable })
                }
                true
            } ?: false
            if (retry && recorded) Result.retry() else {
                withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
                Result.success()
            }
        } finally {
            // Each attempt owns its notification, including a cancelled one superseded by Retry.
            if (foreground && !promotedForeground) {
                runCatching { container.notifications.clearProgress(id.toString()) }
            }
        }
    }
}
