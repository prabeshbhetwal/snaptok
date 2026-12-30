package app.snaptok.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.snaptok.BuildConfig
import app.snaptok.SnapTokApplication
import app.snaptok.core.AvailableQualities
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.FailurePolicy
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.parseBatch
import app.snaptok.core.skippedNote
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.core.videoPlatform
import app.snaptok.data.*
import app.snaptok.download.*
import app.snaptok.security.CookieVault
import app.snaptok.security.CookieVaultSummary
import app.snaptok.security.CustomArgsPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface UiEvent {
    data class Message(val text: String, val openJobId: String? = null) : UiEvent
    data class Accepted(val input: String) : UiEvent
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as SnapTokApplication).container

    val jobs = container.queue.jobs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun observeDownload(id: String): Flow<DownloadJob?> = container.dao.observe(id).distinctUntilChanged()
    internal suspend fun sortMetadata(uris: List<String>, duration: Boolean) =
        app.snaptok.data.loadSortMetadata(getApplication(), container.dao, uris, duration)
    val preferences = container.preferences.state
    val platformPresets = container.preferences.platformPresets
    fun optionsForUrl(url: String): DownloadOptions = container.preferences.optionsFor(url)
    val isLowRamDevice: Boolean = container.isLowRamDevice
    val entitlements = container.entitlements

    private val cookieState = MutableStateFlow(container.cookieVault.summary())
    val cookieSummary: StateFlow<CookieVaultSummary?> = cookieState.asStateFlow()
    var hasStoredCookies by mutableStateOf(container.cookieVault.hasCookies())
        private set

    private val eventChannel = MutableSharedFlow<UiEvent>(extraBufferCapacity = 32)
    val events = eventChannel.asSharedFlow()

    private val scrollTopChannel = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val scrollTopEvents = scrollTopChannel.asSharedFlow()
    fun requestScrollToTop(tabIndex: Int) { scrollTopChannel.tryEmit(tabIndex) }

    val input = MutableStateFlow("")
    private suspend fun accepted(text: String) {
        if (input.value == text) input.value = ""
        eventChannel.emit(UiEvent.Accepted(text))
    }

    val busy = MutableStateFlow(false)
    val updating = MutableStateFlow(false)
    val inspecting = MutableStateFlow(false)
    val qualities = MutableStateFlow<AvailableQualities?>(null)
    val inspectionRevision = MutableStateFlow(UUID.randomUUID().leastSignificantBits)
    val engineVersion = MutableStateFlow("Checking engine…")
    val engineStale = MutableStateFlow(false)
    val engineAgeDays = MutableStateFlow<Long?>(null)
    val caRootCount = MutableStateFlow(0)
    private var inspection: Job? = null
    val page = MutableStateFlow(0)
    val player = MutableStateFlow<DownloadJob?>(null)
    private var openingPlayback: Job? = null
    val storage = MutableStateFlow<StorageSummary?>(null)
    var deleteRequest by mutableStateOf<DeleteRequest?>(null)
    /** Says that a confirmed delete left something alone. It stays until dismissed; a snackbar can be replaced or lost to rotation. */
    var deleteNotice by mutableStateOf<String?>(null)
    private var exporting = false
    val exportInfo = MutableStateFlow<WorkInfo?>(null)
    val recentCompletedJobId = MutableStateFlow<String?>(null)
    private var clearCompletedTask: Job? = null

    fun dismissRecentCompletion() {
        clearCompletedTask?.cancel()
        recentCompletedJobId.value = null
    }

    fun openJob(id: String) {
        openingPlayback?.cancel()
        openingPlayback = viewModelScope.launch {
            val job = container.dao.get(id)
            if (job?.status == JobStatus.SAVED && job.mediaUri != null) player.value = job
            else {
                player.value = null
                page.value = 1
                message("Saved file unavailable. Check this download in Library.")
            }
        }
    }

    fun closePlayer() {
        openingPlayback?.cancel()
        openingPlayback = null
        player.value = null
    }

    fun favourite(job: DownloadJob) = viewModelScope.launch { container.dao.favourite(job.id, !job.favourite) }
    fun collection(job: DownloadJob, name: String) = viewModelScope.launch { container.dao.collection(job.id, name.trim().take(60)) }

    fun setCollectionBulk(ids: Collection<String>, name: String) = viewModelScope.launch {
        val list = ids.distinct()
        if (list.isEmpty()) return@launch
        val clean = name.trim().take(60)
        container.dao.setCollectionForIds(list, clean)
        val unit = if (list.size == 1) "item" else "items"
        message(if (clean.isBlank()) "Removed ${list.size} $unit from collection" else "Added ${list.size} $unit to $clean")
    }

    fun setFavouriteBulk(ids: Collection<String>, favourite: Boolean) = viewModelScope.launch {
        val list = ids.distinct()
        if (list.isEmpty()) return@launch
        container.dao.setFavouriteForIds(list, favourite)
        val unit = if (list.size == 1) "item" else "items"
        message(if (favourite) "Favourited ${list.size} $unit" else "Removed ${list.size} $unit from favourites")
    }

    fun renameCollection(oldName: String, newName: String) = viewModelScope.launch {
        val oldClean = oldName.trim()
        val newClean = newName.trim().take(60)
        if (oldClean.isBlank() || newClean.isBlank() || oldClean == newClean) return@launch
        val updated = container.dao.renameCollection(oldClean, newClean)
        if (updated > 0) message("Renamed collection to $newClean")
    }

    fun deleteCollection(name: String) = viewModelScope.launch {
        val clean = name.trim()
        if (clean.isBlank()) return@launch
        val updated = container.dao.clearCollection(clean)
        if (updated > 0) message("Removed collection \"$clean\". Saved files kept.")
    }

    fun deleteFilesBulk(targets: List<DownloadJob>) = viewModelScope.launch {
        val finished = targets.filter { it.canDelete() }
        if (finished.isEmpty()) {
            message("Only finished downloads can be deleted.")
            return@launch
        }
        try {
            val outcome = container.publication.withLock {
                withContext(NonCancellable) { StorageManager(getApplication(), container.dao, container.queue).deleteAll(finished) }
            }
            finished.forEach { job ->
                job.outputs().forEach { SavedMediaCache.evict(it.uri) }
                SavedMediaCache.evict(job.mediaUri)
            }
            refreshStorage()
            val result = bulkDeleteMessage(outcome.deleted, outcome.changed, outcome.errors.size, outcome.keptFiles)
            if (outcome.changed > 0) deleteNotice = result else message(result)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not delete selected files. Check folder access.")
        }
    }

    fun savePlatform(platform: String, enabled: Boolean) = viewModelScope.launch {
        val label = platformDisplayName(platform, forSettings = true)
        try {
            container.preferences.savePlatform(platform, enabled)
            message(if (enabled) "Current quality and folder saved for $label" else "$label uses app defaults")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message("Could not save platform defaults")
        }
    }

    fun setPlatformQuality(platform: String, height: Int) = viewModelScope.launch {
        val label = platformDisplayName(platform, forSettings = true)
        try {
            require(height in VideoQuality.defaults)
            container.preferences.updatePlatform(platform) { it.copy(qualityHeight = height) }
            message("Quality updated for $label")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message("Could not save quality for $label.")
        }
    }

    fun setPlatformFolder(platform: String, uri: Uri?) = viewModelScope.launch {
        val display = platformDisplayName(platform, forSettings = true)
        try {
            val label = if (uri == null) DEFAULT_DESTINATION else validateFolder(uri)
            container.preferences.updatePlatform(platform) { it.copy(destinationTreeUri = uri?.toString(), destinationLabel = label) }
            message("New $display downloads will save to $label")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message("Could not save that folder for $display. Choose a writable folder.")
        }
    }

    fun refreshStorage() = viewModelScope.launch { storage.value = StorageManager(getApplication(), container.dao, container.queue).summary() }

    fun cleanCache() = viewModelScope.launch {
        val cacheDir = getApplication<Application>().cacheDir
        val stagingBytes = container.queue.cleanTemporaryFiles(File(cacheDir, "staging"))
        val exportBytes = if (container.exportLock.tryLock()) {
            try { withContext(Dispatchers.IO) { StorageManager.cleanOrphanedExports(cacheDir) } }
            finally { container.exportLock.unlock() }
        } else 0L
        message("Cleared ${android.text.format.Formatter.formatFileSize(getApplication(), stagingBytes + exportBytes)} of inactive temporary files")
        refreshStorage()
    }

    fun deleteFile(job: DownloadJob, partialOnly: Boolean = false) = viewModelScope.launch {
        val all = job.outputs().map { it.uri }.distinct()
        val files = if (partialOnly) job.unfinishedOutputs().map { it.uri }.distinct() else all
        try {
            val kept = container.publication.withLock {
                withContext(NonCancellable) {
                    StorageManager(getApplication(), container.dao, container.queue).let { if (partialOnly) it.deletePartial(job) else it.delete(job) }
                }
            }
            message(if (partialOnly) partialDeleteMessage(files.size, kept, all.size - files.size) else singleDeleteMessage(files.size, kept))
            refreshStorage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: DownloadChangedException) {
            deleteNotice = "This download changed, so nothing was deleted. Check it and try again."
        } catch (error: EntryStillListedException) {
            message(error.message!!)
        } catch (_: Exception) {
            message(if (files.size > 1) "Could not delete every file. The entry keeps the rest. Check folder access, then try again."
            else "Could not delete the file. Check folder access, or delete it in Files.")
        } finally {
            // Some files may be gone even if others could not be deleted.
            (if (partialOnly) files else files + listOfNotNull(job.mediaUri)).forEach(SavedMediaCache::evict)
        }
    }

    fun exportMedia(job: DownloadJob, startMs: Long, endMs: Long?, audio: Boolean) = viewModelScope.launch {
        if (exporting) {
            message("An export is already in progress. Check Library.")
            return@launch
        }
        exporting = true
        try {
            observeExport(MediaExportWorker.enqueue(getApplication(), job, startMs, endMs, audio))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            exporting = false
            message("Could not start another export. Check the file and try again.")
        }
    }

    fun cancelQueuedExport(id: UUID) = viewModelScope.launch {
        if (exportInfo.value?.id != id) return@launch
        val work = WorkManager.getInstance(getApplication())
        try {
            // Never cancel a replacement export or interrupt a file being published.
            withContext(Dispatchers.IO) {
                if (work.getWorkInfoById(id).get()?.state == WorkInfo.State.ENQUEUED) {
                    work.cancelWorkById(id).result.get()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not cancel the queued export. Check Library and try again.")
        }
    }

    private suspend fun observeExport(id: UUID) {
        exporting = true
        try {
            val result = WorkManager.getInstance(getApplication()).getWorkInfoByIdFlow(id).filterNotNull().first {
                exportInfo.value = it.takeUnless { info -> info.state.isFinished }
                it.state.isFinished
            }
            when (result.state) {
                WorkInfo.State.SUCCEEDED -> message("Export saved · ${container.dao.get(id.toString())?.destinationLabel ?: "Library"}")
                WorkInfo.State.CANCELLED -> message("Export cancelled.")
                else -> message(result.outputData.getString("message") ?: "The export could not finish. Try again from the original file.")
            }
        } finally {
            exportInfo.value = null
            exporting = false
        }
    }

    fun enqueueSelection(
        text: String,
        quality: Int?,
        indices: Set<Int>,
        audio: Boolean,
        batch: Boolean,
        photoOverride: DownloadOptions? = null,
    ) = viewModelScope.launch {
        if (busy.value) return@launch
        busy.value = true
        try {
            val settings = preferences.value
            val allowAny = settings.allowAnyHttps
            val batchLinks = if (batch) parseBatch(text, allowAnyHttps = allowAny, allowPlaylists = true) else null
            val links = batchLinks?.links ?: listOf(VideoLink.parse(text, allowAnyHttps = allowAny, allowPlaylists = true))
            val inspected = qualities.value?.takeIf { !batch && it.url == links.single().url }

            // If the user inspected a playlist and selected specific items, enqueue those playlist URLs cleanly.
            if (!batch && inspected != null && inspected.isPlaylist && inspected.items.isNotEmpty()) {
                val chosenItems = inspected.items.filter { it.index in indices && it.url.isNotBlank() }
                if (chosenItems.isEmpty()) {
                    message("Choose at least one item from the playlist.")
                    return@launch
                }
                val defaults = container.preferences.optionsFor(inspected.url)
                val options = defaults.copy(
                    qualityHeight = quality ?: defaults.qualityHeight,
                    audioOnly = audio,
                    itemIndex = 1,
                )
                val result = container.queue.enqueuePlaylistForResult(chosenItems.map { it.url }, options, cap = settings.playlistCap)
                if (result.outcome == SaveOutcome.QUEUED || result.outcome == SaveOutcome.SAVED) accepted(text)
                message(result.message)
                return@launch
            }

            // Handle direct playlist submission according to user's playlistMode preference.
            if (!batch && links.size == 1 && VideoLink.isPlaylistUrl(links.single().url)) {
                val playlistUrl = links.single().url
                if (settings.playlistMode == "whole") {
                    val defaults = container.preferences.optionsFor(playlistUrl)
                    val options = defaults.copy(qualityHeight = quality ?: defaults.qualityHeight, audioOnly = audio, itemIndex = 1)
                    val result = container.linkSubmission().savePlaylist(playlistUrl, options)
                    if (result.outcome != SaveOutcome.FAILED) accepted(text)
                    message(result.message)
                    return@launch
                } else if (settings.playlistMode == "ask" && !playlistUrl.contains("watch?v=")) {
                    busy.value = false
                    inspect(playlistUrl)
                    message("Playlist detected · pick items in Options to download.")
                    return@launch
                }
            }

            val chosen = if (batch) setOf(1) else indices.ifEmpty { setOf(1) }
            val note = batchLinks?.skippedNote().orEmpty()

            // Pasted playlist links follow the playlist setting too. One plain link keeps the path below.
            if (batch && (links.size > 1 || VideoLink.isPlaylistUrl(links.single().url) ||
                    (audio && usesPhotoPostRoute(links.single().url)))) {
                val result = container.linkSubmission().saveBatch(links.map { it.url }) { url ->
                    val defaults = container.preferences.optionsFor(url)
                    defaults.copy(qualityHeight = quality ?: defaults.qualityHeight, itemIndex = 1, audioOnly = audio)
                }
                // Links that queued nothing stay in the box.
                if (result.leftover.isEmpty()) accepted(text)
                else if (input.value == text) input.value = result.leftover.joinToString("\n")
                message(result.message + note)
                return@launch
            }
            var count = 0
            var last = ""
            for (link in links) for (index in chosen.sorted()) {
                val defaults = container.preferences.optionsFor(link.url)
                val photo = photoOverride?.takeIf { !batch && !audio && canContainPhotoPost(link.url) } ?: defaults
                val options = defaults.copy(
                    qualityHeight = quality ?: defaults.qualityHeight,
                    itemIndex = index,
                    audioOnly = audio,
                    photoMode = photo.photoMode,
                    slideSeconds = photo.slideSeconds,
                    slideMusic = photo.slideMusic,
                )
                last = container.queue.enqueue(link.url, options)
                count++
                if (links.size == 1 && chosen.size == 1 && last == "Already saved") {
                    val existing = container.dao.findRequest(container.dao.requestKeyFor(link.url, options))
                    accepted(text)
                    eventChannel.emit(UiEvent.Message("Already saved$note", existing?.id))
                    return@launch
                }
            }
            accepted(text)
            message((if (count == 1) last else "$count links processed. Existing saves were kept.") + note)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val safeMessage = if (e is IllegalArgumentException) {
                e.message ?: "Could not queue these links"
            } else {
                FailurePolicy.classify(e, container.engine.isStale()).message
            }
            message(safeMessage)
        } finally {
            busy.value = false
        }
    }

    init {
        viewModelScope.launch {
            val active = WorkManager.getInstance(getApplication()).getWorkInfosForUniqueWorkFlow(MediaExportWorker.NAME)
                .first().firstOrNull { !it.state.isFinished }
            if (!exporting && active != null) observeExport(active.id)
        }
        viewModelScope.launch {
            container.engine.healthRevision.collect { refreshEngineHealth() }
        }
        viewModelScope.launch {
            var previous: Map<String, String>? = null
            jobs.collect { current ->
                val old = previous
                previous = current.associate { it.id to it.status }
                if (old != null) current.forEach { job ->
                    if (old.containsKey(job.id) && !job.requestKey.startsWith("import:") && old[job.id] != job.status &&
                        (job.status == JobStatus.SAVED || job.status == JobStatus.FAILED)) {
                        if (job.status == JobStatus.SAVED) {
                            recentCompletedJobId.value = job.id
                            clearCompletedTask?.cancel()
                            clearCompletedTask = viewModelScope.launch {
                                delay(90_000L)
                                if (recentCompletedJobId.value == job.id) recentCompletedJobId.value = null
                            }
                        }
                        message(if (job.status == JobStatus.SAVED) "Download complete · ${job.destinationLabel}" else job.error ?: "Download failed")
                    }
                }
            }
        }
    }

    private suspend fun message(text: String) { eventChannel.emit(UiEvent.Message(text)) }
    fun notify(text: String) { viewModelScope.launch { message(text) } }

    fun enqueue(text: String, qualityHeight: Int) = enqueue(text, preferences.value.options.copy(qualityHeight = qualityHeight))
    private fun enqueue(text: String, options: DownloadOptions) = viewModelScope.launch {
        if (busy.value) return@launch
        busy.value = true
        try {
            val result = container.queue.enqueue(text, options)
            accepted(text)
            message(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message(if (e is IllegalArgumentException) e.message.orEmpty() else "Could not schedule the download. Reopen SnapTok to recover the queue.")
        } finally {
            busy.value = false
        }
    }

    fun cancelInspection() {
        inspection?.cancel()
        inspecting.value = false
    }

    fun invalidateQualities() {
        cancelInspection()
        qualities.value = null
    }

    fun inspect(text: String) {
        val previous = inspection
        previous?.cancel()
        val settings = preferences.value
        val parsed = try {
            VideoLink.parse(text, allowAnyHttps = settings.allowAnyHttps, allowPlaylists = true)
        } catch (error: IllegalArgumentException) {
            invalidateQualities()
            notify(error.message ?: "Check the link and try again.")
            return
        }
        if (qualities.value?.url != parsed.url) qualities.value = null
        inspection = viewModelScope.launch {
            previous?.join()
            inspecting.value = true
            try {
                qualities.value = container.engine.inspect(
                    url = parsed.url,
                    playlistCap = settings.playlistCap,
                    useCookies = settings.options.useCookies,
                )
                inspectionRevision.value++
            } catch (_: TimeoutCancellationException) {
                message("Checking formats timed out. You can still download in Best available.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(if (e is IllegalArgumentException) e.message.orEmpty() else "Could not check available formats. You can still download in Best available.")
            } finally {
                inspecting.value = false
            }
        }
    }

    fun setDefaultQuality(height: Int) = changeSettings { it.copy(options = it.options.copy(qualityHeight = height)) }

    fun changeSettings(transform: (DownloadSettings) -> DownloadSettings) = viewModelScope.launch {
        try {
            container.preferences.update(transform)
            container.notifications.refreshPreferences()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not save this preference. Please try again.")
        }
    }

    fun completeOnboarding() = changeSettings { it.copy(onboardingDone = true) }

    fun saveCustomArgs(raw: String): CustomArgsPolicy.Result {
        val result = CustomArgsPolicy.parse(raw)
        if (result is CustomArgsPolicy.Result.Valid) {
            changeSettings { it.copy(options = it.options.copy(customArgs = raw.trim())) }
            notify(if (raw.isBlank()) "Custom extractor flags cleared" else "Custom extractor flags saved")
        }
        return result
    }

    fun importCookiesFromUri(uri: Uri) = viewModelScope.launch {
        try {
            val content = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = stream.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > CookieVault.MAX_BYTES) {
                            throw IllegalArgumentException("Cookie file exceeds the 1 MB safety limit.")
                        }
                        buffer.write(chunk, 0, read)
                    }
                    buffer.toString(Charsets.UTF_8.name())
                } ?: throw IllegalArgumentException("Could not read the selected cookie file.")
            }
            val summary = container.cookieVault.importCookies(content)
            hasStoredCookies = true
            cookieState.value = summary
            changeSettings { it.copy(options = it.options.copy(useCookies = true)) }
            message("Saved ${summary.cookieCount} cookies across ${summary.domainCount} sites")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val text = if (e is IllegalArgumentException) e.message else null
            message(text ?: "Could not import cookies. Check that the file uses cookies.txt format.")
        }
    }

    fun importCookiesText(raw: String) = viewModelScope.launch {
        try {
            val summary = container.cookieVault.importCookies(raw)
            hasStoredCookies = true
            cookieState.value = summary
            changeSettings { it.copy(options = it.options.copy(useCookies = true)) }
            message("Saved ${summary.cookieCount} cookies across ${summary.domainCount} sites")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val text = if (e is IllegalArgumentException) e.message else null
            message(text ?: "Could not import cookies. Check that it uses cookies.txt format.")
        }
    }

    fun setCookieDomainEnabled(domain: String, enabled: Boolean) = viewModelScope.launch {
        runCatching { container.cookieVault.setDomainEnabled(domain, enabled) }
            .onSuccess { updated -> if (updated != null) cookieState.value = updated }
    }

    fun setAllowGenericCookieSites(allow: Boolean) = viewModelScope.launch {
        runCatching { container.cookieVault.setAllowGenericSites(allow) }
            .onSuccess { updated -> if (updated != null) cookieState.value = updated }
    }

    fun buildSafeDiagnostics(job: DownloadJob): String = DownloadDiagnostics.buildSafeReport(
        appVersion = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        engineVersion = container.engine.version(),
        apiLevel = android.os.Build.VERSION.SDK_INT,
        platform = videoPlatform(job.url),
        status = job.status,
        diagnostic = job.diagnostic,
        attempts = job.attempts,
        usesCookies = job.useCookies,
    )

    fun clearCookies() = viewModelScope.launch {
        container.cookieVault.clear()
        hasStoredCookies = container.cookieVault.hasCookies()
        cookieState.value = null
        changeSettings { it.copy(options = it.options.copy(useCookies = false)) }
        message(if (hasStoredCookies) "Cookies are off. Android could not remove the vault. Try clearing it again."
            else "Cookies Vault cleared and turned off")
    }

    fun chooseFolder(uri: Uri) = viewModelScope.launch {
        try {
            val label = validateFolder(uri)
            container.preferences.update { it.copy(options = it.options.copy(destinationTreeUri = uri.toString(), destinationLabel = label)) }
            message("New downloads will save to $label")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("That folder is not writable. Choose a subfolder in Movies or Downloads.")
        }
    }

    private suspend fun validateFolder(uri: Uri): String = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        FolderStorage(context).labelAndValidate(uri)
    }

    fun resetFolder() = changeSettings { it.copy(options = it.options.copy(destinationTreeUri = null, destinationLabel = DEFAULT_DESTINATION)) }

    fun retry(id: String) = viewModelScope.launch {
        try {
            container.queue.retry(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not schedule a retry. Reopen SnapTok.")
        }
    }

    fun retryWithFolder(id: String, uri: Uri?) = viewModelScope.launch {
        val label = try {
            if (uri == null) DEFAULT_DESTINATION else validateFolder(uri)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message("That folder is not writable. Choose a subfolder in Movies or Downloads.")
            return@launch
        }
        recoverDownload { container.queue.retryWithFolder(id, uri?.toString(), label) }
    }

    fun retryWithSizeLimit(job: DownloadJob, maxSizeMb: Int) = viewModelScope.launch {
        recoverDownload { container.queue.retryWithSizeLimit(job.id, maxSizeMb) }
    }

    fun retryWithoutMusic(id: String) = viewModelScope.launch {
        recoverDownload { container.queue.retryWithoutMusic(id) }
    }

    private suspend fun recoverDownload(action: suspend () -> String) {
        try {
            message(action())
        } catch (error: CancellationException) {
            throw error
        } catch (error: IllegalArgumentException) {
            message(error.message ?: "Could not retry this download.")
        } catch (_: Exception) {
            message("Could not schedule a retry. Reopen SnapTok.")
        }
    }

    fun cancel(id: String) = viewModelScope.launch {
        try {
            container.queue.cancel(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not cancel. Check download history.")
        }
    }

    fun removeHistory(id: String) = viewModelScope.launch {
        try {
            if (container.dao.removeFinished(id) > 0) message("Removed from history. Saved file kept.")
            else message("Could not remove this entry. Delete its files first, or wait for the download to finish.")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message("Could not remove this entry. Please try again.")
        }
    }

    fun retryInCurrentFolder(job: DownloadJob) = if (job.requestKey.startsWith("export:")) {
        viewModelScope.launch { message("Export again from the original file.") }
    } else {
        enqueue(job.url, container.preferences.optionsFor(job.url).copy(itemIndex = job.itemIndex, audioOnly = job.audioOnly))
    }

    fun updateEngine() = viewModelScope.launch {
        if (updating.value) return@launch
        updating.value = true
        try {
            engineUpdateFailure {
                container.engine.update()
                message("Download engine is up to date")
            }?.let { message(it) }
        } finally {
            updating.value = false
        }
    }

    fun updateEngineAndRetry(jobId: String) = viewModelScope.launch {
        if (updating.value) {
            message("Engine update already in progress…")
            return@launch
        }
        updating.value = true
        try {
            engineUpdateFailure(onSuccess = {
                container.queue.retry(jobId)
                message("Retrying download")
            }) {
                message("Updating download engine…")
                container.engine.update()
            }?.let { message(it) }
        } finally {
            updating.value = false
        }
    }

    private suspend fun refreshEngineHealth() {
        val health = withContext(Dispatchers.IO) { container.engine.health() }
        engineVersion.value = health.version
        engineStale.value = health.ageDays?.let { it > DownloadDiagnostics.STALE_DAYS } ?: false
        engineAgeDays.value = health.ageDays
        caRootCount.value = health.caRootCount
    }
}
