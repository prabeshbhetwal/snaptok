package app.snaptok.data

import android.content.Context
import androidx.work.*
import app.snaptok.core.VideoLink
import app.snaptok.download.DownloadWorker
import app.snaptok.download.MediaNaming
import app.snaptok.security.CustomArgsPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What the queue did with one link or one playlist. FAILED work may still have left a row behind. */
data class Enqueued(val message: String, val outcome: SaveOutcome)

private const val ALREADY_SAVED = "Already saved"

class DownloadQueue(
    private val dao: DownloadDao,
    private val scheduler: DownloadScheduler,
    private val defaultOptions: () -> DownloadOptions = { DownloadOptions() },
    private val fileExists: (String) -> Boolean = { true },
    private val allowAnyHttps: () -> Boolean = { true },
    private val allowPlaylists: () -> Boolean = { true },
    private val skipDuplicates: () -> Boolean = { true },
    private val platformOptions: ((String) -> DownloadOptions)? = null,
) {
    private val lock = Mutex()
    /** Entries whose files are being deleted, guarded by [lock]. */
    private val removals = mutableMapOf<String, CompletableDeferred<Unit>>()
    internal val attempts = JobAttempts()
    val jobs = dao.observeAll()

    /**
     * Runs [remove] on the entry as it is now. Until it returns, anything that would queue this entry again waits;
     * other downloads are not held up, however slow its files are to delete. Call it under the publication lock at most.
     */
    internal suspend fun <T> removing(id: String, remove: suspend (DownloadJob?) -> T): T {
        val removal = CompletableDeferred<Unit>()
        val entry = withEntry({ dao.get(id) }) { entry -> entry.also { if (it != null) removals[id] = removal } }
        try {
            return remove(entry)
        } finally {
            withContext(NonCancellable) { lock.withLock { if (removals[id] === removal) removals.remove(id) } }
            removal.complete(Unit)
        }
    }

    /** Runs [action] under the queue lock once the entry it [find]s is not being removed. The wait itself holds no lock. */
    private suspend fun <T> withEntry(find: suspend () -> DownloadJob?, action: suspend (DownloadJob?) -> T): T {
        while (true) {
            val removal = lock.withLock {
                val entry = find()
                entry?.let { removals[it.id] } ?: return action(entry)
            }
            removal.await()
        }
    }

    /** Cancelling while this waits for the queue or looks the link up writes nothing. Once writing starts it finishes. */
    suspend fun enqueue(text: String, requested: DownloadOptions? = null): String {
        val link = VideoLink.parse(
            text = text,
            allowAnyHttps = allowAnyHttps(),
            allowPlaylists = allowPlaylists(),
        )
        val base = requested ?: platformOptions?.invoke(link.url) ?: defaultOptions()
        val options = if (base.audioOnly && base.destinationTreeUri == null) {
            base.copy(destinationLabel = "Music · Music/SnapTok")
        } else {
            base
        }
        validateOptions(options)

        var key = ""
        return withEntry({
            key = dao.requestKeyFor(link.url, options, ::filesAvailable)
            dao.findRequest(key)
        }) { existing -> enqueue(link.url, options, key, existing) }
    }

    private suspend fun enqueue(url: String, options: DownloadOptions, key: String, existing: DownloadJob?): String {
        // Nothing may suspend between this check and the first write below; the file check repeats it.
        currentCoroutineContext().ensureActive()
        if (existing != null) {
            if (existing.status == JobStatus.SAVED) {
                val available = filesAvailable(existing)
                currentCoroutineContext().ensureActive()
                if (available && skipDuplicates()) return ALREADY_SAVED
                if (available) {
                    // User disabled skipDuplicates: enqueue a distinct copy with a fresh requestKey suffix.
                    val copyId = UUID.randomUUID().toString()
                    val copyJob = newJob(copyId, url, options, "$key|copy=$copyId")
                    insertAndSchedule(copyJob)
                    return "Queued — you can keep scrolling"
                }
                requeue(existing.id) {
                    dao.requestOptions(existing.id, options)
                    // Older entries hold their file only in mediaUri, which missing() clears.
                    dao.outputs(existing.id, encodeOutputs(existing.outputs()))
                    dao.missing(existing.id)
                }
                return "Saved file missing — downloading again"
            }
            if (existing.status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
                requeue(existing.id) {
                    dao.requestOptions(existing.id, options)
                    dao.reset(existing.id)
                }
                return "Queued again"
            }
            withContext(NonCancellable) { schedule(existing.id) }
            return "Already queued"
        }

        val job = newJob(UUID.randomUUID().toString(), url, options, key)
        insertAndSchedule(job)
        return "Queued — you can keep scrolling"
    }

    /**
     * False when any file of a saved [job] is gone, for example deleted in Gallery. An entry left with only subtitles,
     * after its media was deleted, has nothing to open and can be downloaded again.
     */
    suspend fun filesAvailable(job: DownloadJob): Boolean = withContext(Dispatchers.IO) {
        job.outputs().let { outputs -> outputs.any { it.isMedia } && outputs.all { fileExists(it.uri) } }
    }

    /** [enqueue] with a typed answer, so no caller has to read the message or the database. */
    suspend fun enqueueForResult(text: String, requested: DownloadOptions? = null): Enqueued {
        val message = enqueue(text, requested)
        return Enqueued(message, if (message == ALREADY_SAVED) SaveOutcome.SAVED else SaveOutcome.QUEUED)
    }

    suspend fun enqueuePlaylist(
        urls: List<String>,
        requested: DownloadOptions? = null,
        cap: Int = 50,
    ): String = enqueuePlaylistForResult(urls, requested, cap).message

    /** Cancelling stops before the next item. An item that has started is stored and scheduled. */
    suspend fun enqueuePlaylistForResult(
        urls: List<String>,
        requested: DownloadOptions? = null,
        cap: Int = 50,
    ): Enqueued {
        val bounded = urls.distinct()
        val limit = cap.coerceIn(1, 100)
        if (bounded.size > limit) return Enqueued(
            "You selected ${bounded.size} items. Choose up to $limit or raise the playlist limit in Settings.",
            SaveOutcome.NEEDS_ACTION,
        )
        if (bounded.isEmpty()) return Enqueued("No downloadable items found in this playlist", SaveOutcome.FAILED)
        var queued = 0
        var existing = 0
        var saved = 0
        var failed = 0
        for (itemUrl in bounded) {
            currentCoroutineContext().ensureActive()
            val result = try {
                enqueue(itemUrl, requested)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                failed++
                continue
            }
            if (result == ALREADY_SAVED) saved++
            if (result.startsWith("Already")) existing++ else queued++
        }
        val summary = when {
            queued > 0 && existing > 0 -> "Queued $queued items ($existing already in Library)"
            queued > 0 -> "Queued $queued playlist items"
            existing > 0 -> "All $existing playlist items are already in Library"
            else -> "No playlist items could be queued"
        }
        return when {
            failed > 0 && queued + existing > 0 -> Enqueued("$summary. $failed could not be queued.", SaveOutcome.FAILED)
            failed > 0 -> Enqueued("$summary. Open SnapTok to recover the queue.", SaveOutcome.FAILED)
            queued == 0 && saved == existing -> Enqueued(summary, SaveOutcome.SAVED)
            else -> Enqueued(summary, SaveOutcome.QUEUED)
        }
    }

    suspend fun retry(id: String) = withEntry({ dao.get(id) }) { job ->
        if (job != null) {
            requireDirectDownload(job)
            requeue(id) { dao.reset(id) }
        }
    }

    suspend fun retryWithFolder(id: String, tree: String?, label: String): String = recover(id) { options ->
        val destination = if (tree == null && options.audioOnly) "Music · Music/SnapTok" else label
        options.copy(destinationTreeUri = tree, destinationLabel = destination)
    }

    suspend fun retryWithSizeLimit(id: String, limit: Int): String = recover(id) { options ->
        require(limit > options.maxSizeMb && limit <= 4096) { "Choose a higher file size limit." }
        options.copy(maxSizeMb = limit)
    }

    suspend fun retryWithoutMusic(id: String): String = recover(id) { options ->
        require(options.slideMusic && options.photoMode in listOf("slideshow", "both")) {
            "This download has no requested slideshow soundtrack."
        }
        options.copy(slideMusic = false)
    }

    private suspend fun recover(id: String, change: (DownloadOptions) -> DownloadOptions): String = withEntry({ dao.get(id) }) { entry ->
        val job = requireNotNull(entry) { "This download is no longer in Library." }
        requireDirectDownload(job)
        require(job.status == JobStatus.FAILED) { "This download is no longer eligible for recovery." }
        require(job.mediaUri == null && job.outputsJson == "[]") {
            if (job.outputs().all { it.unfinished }) "Delete the partial files before starting another download."
            else "This download still has files from an earlier save. Retry it with the same options."
        }
        val options = change(
            DownloadOptions(
                qualityHeight = job.qualityHeight,
                destinationTreeUri = job.destinationTreeUri,
                destinationLabel = job.destinationLabel,
                unmetered = job.unmetered,
                charging = job.charging,
                maxSizeMb = job.maxSizeMb,
                itemIndex = job.itemIndex,
                audioOnly = job.audioOnly,
                photoMode = job.photoMode,
                slideSeconds = job.slideSeconds,
                slideMusic = job.slideMusic,
                container = job.container,
                audioFormat = job.audioFormat,
                subfolderMode = job.subfolderMode,
                filenameTemplate = job.filenameTemplate,
                embedMetadata = job.embedMetadata,
                downloadSubtitles = job.downloadSubtitles,
                useCookies = job.useCookies,
                customArgs = job.customArgs,
            )
        )
        val key = if (options.destinationTreeUri == job.destinationTreeUri && options.slideMusic == job.slideMusic) {
            job.requestKey
        } else {
            // The same rule as for a new request, which must find this entry again.
            dao.requestKeyFor(job.url, options, ::filesAvailable)
        }
        val existing = dao.findRequest(key)
        require(existing == null || existing.id == id) { "This download already has an entry with those options. Check Library." }
        val requeued = requeue(id) {
            dao.resetWithRecoveryOptions(id, options.destinationTreeUri, options.destinationLabel, options.maxSizeMb, options.slideMusic, key)
        }
        require(requeued == 1) { "This download is no longer eligible for recovery." }
        "Queued again"
    }

    suspend fun cancel(id: String) = lock.withLock {
        if (dao.cancel(id) > 0) scheduler.cancel(id)
    }

    /** A delayed tap on an old notification must not change a later attempt. */
    internal suspend fun notificationAction(id: String, workId: String, retry: Boolean): Boolean =
        withEntry({ dao.get(id) }) { job ->
            if (job == null || !scheduler.isCurrent(id, workId)) return@withEntry false
            requireDirectDownload(job)
            if (retry) {
                if (job.status != JobStatus.FAILED || job.unfinishedOutputs().isNotEmpty()) return@withEntry false
                requeue(id) { dao.reset(id) } == 1
            } else {
                if (dao.cancel(id) == 0) return@withEntry false
                withContext(NonCancellable) { scheduler.cancel(id) }
                true
            }
        }

    suspend fun cleanTemporaryFiles(root: java.io.File): Long = lock.withLock {
        val active = dao.incomplete().map { it.id }.toSet()
        withContext(Dispatchers.IO) {
            var bytes = 0L
            root.listFiles().orEmpty().filter { it.isDirectory && it.name !in active }.forEach { folder ->
                val size = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (folder.deleteRecursively()) bytes += size
            }
            bytes
        }
    }

    suspend fun reconcile() = lock.withLock {
        for (job in dao.incomplete()) {
            if (job.requestKey.startsWith("import:")) continue
            if (job.requestKey.startsWith("export:")) {
                dao.failUnfinished(job.id, "The export was interrupted. Export again from the original file.")
                continue
            }
            schedule(job.id)
        }
    }

    private fun validateOptions(options: DownloadOptions) {
        require(options.itemIndex in FIRST_ITEM_ONLY..100 && options.maxSizeMb in 10..4096) { "Invalid download options" }
        require(options.photoMode in listOf("images", "slideshow", "both") && options.slideSeconds in 2..10) {
            "Invalid photo-post options"
        }
        require(options.container in VIDEO_CONTAINERS) { "Unsupported video container" }
        require(options.audioFormat in AUDIO_FORMATS) { "Unsupported audio format" }
        require(options.subfolderMode in MediaNaming.SUBFOLDERS.map { it.first }) { "Unsupported subfolder mode" }
        require(options.filenameTemplate in MediaNaming.TEMPLATES.map { it.first }) { "Unsupported filename template" }
        val argsResult = CustomArgsPolicy.parse(options.customArgs)
        require(argsResult is CustomArgsPolicy.Result.Valid) {
            (argsResult as CustomArgsPolicy.Result.Rejected).reason
        }
    }

    private fun newJob(id: String, url: String, options: DownloadOptions, requestKey: String) = DownloadJob(
        id = id,
        url = url,
        qualityHeight = options.qualityHeight,
        destinationTreeUri = options.destinationTreeUri,
        destinationLabel = options.destinationLabel,
        unmetered = options.unmetered,
        charging = options.charging,
        maxSizeMb = options.maxSizeMb,
        itemIndex = options.itemIndex,
        audioOnly = options.audioOnly,
        photoMode = options.photoMode,
        slideSeconds = options.slideSeconds,
        slideMusic = options.slideMusic,
        container = options.container,
        audioFormat = options.audioFormat,
        subfolderMode = options.subfolderMode,
        filenameTemplate = options.filenameTemplate,
        embedMetadata = options.embedMetadata,
        downloadSubtitles = options.downloadSubtitles,
        useCookies = options.useCookies,
        customArgs = options.customArgs.trim(),
        requestKey = requestKey,
    )

    private fun requireDirectDownload(job: DownloadJob) {
        require(!job.requestKey.startsWith("export:")) { "Export again from the original file." }
        require(!job.requestKey.startsWith("import:")) { "Imported files cannot be re-downloaded." }
    }

    /** A caller that goes away between the two steps must not leave a Queued row without work. */
    private suspend fun requeue(id: String, reset: suspend () -> Int): Int = withContext(NonCancellable) {
        attempts.supersede(id, reset).also { changed -> if (changed > 0) schedule(id, replace = true) }
    }

    private suspend fun insertAndSchedule(job: DownloadJob) = withContext(NonCancellable) {
        dao.insert(job)
        schedule(job.id)
    }

    private suspend fun schedule(id: String, replace: Boolean = false) = scheduler.schedule(id, replace)
}

interface DownloadScheduler {
    suspend fun isCurrent(id: String, workId: String): Boolean = false
    suspend fun schedule(id: String, replace: Boolean)
    suspend fun cancel(id: String)
}

class AndroidDownloadScheduler(context: Context, private val dao: DownloadDao) : DownloadScheduler {
    private val appContext = context.applicationContext
    private val work get() = WorkManager.getInstance(appContext)
    override suspend fun isCurrent(id: String, workId: String): Boolean = withContext(Dispatchers.IO) {
        work.getWorkInfosForUniqueWork(name(id)).get().singleOrNull()?.id?.toString() == workId
    }
    override suspend fun cancel(id: String) { withContext(Dispatchers.IO) { work.cancelUniqueWork(name(id)).result.get() } }
    override suspend fun schedule(id: String, replace: Boolean) {
        val job = dao.get(id) ?: return
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("jobId" to id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (job.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresCharging(job.charging)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            // Older Android promotes expedited jobs before the worker can wait for a slot.
            .apply { if (!job.charging && android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .addTag("downloads")
            .build()
        withContext(Dispatchers.IO) {
            work.enqueueUniqueWork(name(id), if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request).result.get()
        }
    }
    private fun name(id: String) = "download-$id"
}
