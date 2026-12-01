package app.snaptok.data

import android.content.Context
import androidx.work.*
import app.snaptok.BuildConfig
import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.core.VideoLink
import app.snaptok.download.DownloadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

class DownloadQueue(private val dao: DownloadDao, private val scheduler: DownloadScheduler, private val defaultOptions: () -> DownloadOptions = { DownloadOptions() },
    private val fileExists: (String) -> Boolean = { true },
    private val publicPreview: Boolean = BuildConfig.PUBLIC_PREVIEW,
    private val platformOptions: ((String) -> DownloadOptions)? = null) {
    private val lock = Mutex()
    val jobs = dao.observeAll()

    suspend fun enqueue(text: String, requested: DownloadOptions? = null): String = lock.withLock {
        PublicPreviewPolicy.requireDirectLinksEnabled(publicPreview)
        val link = VideoLink.parse(text)
        val base = requested ?: platformOptions?.invoke(link.url) ?: defaultOptions()
        val options = if (base.audioOnly && base.destinationTreeUri == null) base.copy(destinationLabel = "Music · Music/SnapTok") else base
        require(options.itemIndex in 1..50 && options.maxSizeMb in 10..4096) { "Invalid download options" }
        require(options.photoMode in listOf("images", "slideshow", "both") && options.slideSeconds in 2..10) { "Invalid photo-post options" }
        val existing = dao.findRequest(downloadRequestKey(link.url, options))
        if (existing != null) {
            if (existing.status == JobStatus.SAVED) {
                val available = kotlinx.coroutines.withContext(Dispatchers.IO) { existing.outputs().let { outputs -> outputs.isNotEmpty() && outputs.all { fileExists(it.uri) } } }
                if (available) return@withLock "Already saved"
                dao.requestOptions(existing.id, options.unmetered, options.charging, options.maxSizeMb)
                dao.missing(existing.id); schedule(existing.id, replace = true)
                return@withLock "Saved file missing — downloading again"
            }
            if (existing.status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
                dao.requestOptions(existing.id, options.unmetered, options.charging, options.maxSizeMb)
                dao.reset(existing.id)
                schedule(existing.id, replace = true)
                return@withLock "Queued again"
            }
            schedule(existing.id)
            return@withLock "Already queued"
        }
        val job = DownloadJob(UUID.randomUUID().toString(), link.url,
            qualityHeight = options.qualityHeight, destinationTreeUri = options.destinationTreeUri,
            destinationLabel = options.destinationLabel, unmetered = options.unmetered, charging = options.charging,
            maxSizeMb = options.maxSizeMb, itemIndex = options.itemIndex, audioOnly = options.audioOnly,
            photoMode = options.photoMode, slideSeconds = options.slideSeconds, slideMusic = options.slideMusic,
            requestKey = downloadRequestKey(link.url, options))
        dao.insert(job)
        schedule(job.id)
        "Queued — you can keep scrolling"
    }

    suspend fun retry(id: String) = lock.withLock {
        val job = dao.get(id) ?: return@withLock
        requireDirectDownload(job)
        if (dao.reset(id) > 0) schedule(id, replace = true)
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
        require(options.slideMusic && options.photoMode in listOf("slideshow", "both")) { "This download has no requested slideshow soundtrack." }
        options.copy(slideMusic = false)
    }

    private suspend fun recover(id: String, change: (DownloadOptions) -> DownloadOptions): String = lock.withLock {
        val job = requireNotNull(dao.get(id)) { "This download is no longer in Library." }
        requireDirectDownload(job)
        require(job.status == JobStatus.FAILED) { "This download is no longer eligible for recovery." }
        require(job.mediaUri == null && job.outputsJson == "[]") { "Delete the partial files before starting another download." }
        val options = change(DownloadOptions(
            qualityHeight = job.qualityHeight, destinationTreeUri = job.destinationTreeUri,
            destinationLabel = job.destinationLabel, unmetered = job.unmetered, charging = job.charging,
            maxSizeMb = job.maxSizeMb, itemIndex = job.itemIndex, audioOnly = job.audioOnly,
            photoMode = job.photoMode, slideSeconds = job.slideSeconds, slideMusic = job.slideMusic
        ))
        val key = if (options.destinationTreeUri == job.destinationTreeUri && options.slideMusic == job.slideMusic) job.requestKey else downloadRequestKey(job.url, options)
        val existing = dao.findRequest(key)
        require(existing == null || existing.id == id) { "This download already has an entry with those options. Check Library." }
        require(dao.resetWithRecoveryOptions(id, options.destinationTreeUri, options.destinationLabel, options.maxSizeMb, options.slideMusic, key) == 1) {
            "This download is no longer eligible for recovery."
        }
        schedule(id, replace = true)
        "Queued again"
    }

    suspend fun cancel(id: String) = lock.withLock {
        if (dao.cancel(id) > 0) scheduler.cancel(id)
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
            if (publicPreview) {
                if (dao.failUnfinished(job.id, PublicPreviewPolicy.IMPORT_FROM_SOURCE) == 1) {
                    // The public worker independently rejects work that the scheduler fails to cancel.
                    runCatching { scheduler.cancel(job.id) }.onFailure { if (it is CancellationException) throw it }
                }
            } else schedule(job.id)
        }
    }

    private fun requireDirectDownload(job: DownloadJob) {
        require(!job.requestKey.startsWith("export:")) { "Export again from the original file." }
        require(!job.requestKey.startsWith("import:")) { PublicPreviewPolicy.IMPORT_INTERRUPTED }
        PublicPreviewPolicy.requireDirectLinksEnabled(publicPreview)
    }

    private suspend fun schedule(id: String, replace: Boolean = false) = scheduler.schedule(id, replace)
}

interface DownloadScheduler {
    suspend fun schedule(id: String, replace: Boolean)
    suspend fun cancel(id: String)
}

class AndroidDownloadScheduler(context: Context, private val dao: DownloadDao) : DownloadScheduler {
    private val appContext = context.applicationContext
    private val work get() = WorkManager.getInstance(appContext)
    override suspend fun cancel(id: String) { withContext(Dispatchers.IO) { work.cancelUniqueWork(name(id)).result.get() } }
    override suspend fun schedule(id: String, replace: Boolean) {
        val job = dao.get(id) ?: return
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("jobId" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (job.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresCharging(job.charging).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply { if (!job.charging) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .addTag("downloads")
            .build()
        withContext(Dispatchers.IO) {
            work.enqueueUniqueWork(name(id), if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request).result.get()
        }
    }
    private fun name(id: String) = "download-$id"
}
