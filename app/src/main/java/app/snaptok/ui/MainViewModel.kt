package app.snaptok.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.snaptok.SnapTokApplication
import app.snaptok.core.AvailableQualities
import app.snaptok.core.VideoLink
import app.snaptok.core.canContainPhotoPost
import app.snaptok.core.VideoQuality
import app.snaptok.data.*
import app.snaptok.download.FolderStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.UUID
import app.snaptok.download.*
import app.snaptok.core.parseBatch
import app.snaptok.core.skippedNote

sealed interface UiEvent {
    data class Message(val text: String, val openJobId: String? = null) : UiEvent
    data class Accepted(val input: String) : UiEvent
}

internal sealed interface MediaImportStatus {
    data object Ready : MediaImportStatus
    data object Importing : MediaImportStatus
    data class Saved(val count: Int) : MediaImportStatus
    data class Failed(val message: String) : MediaImportStatus
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as SnapTokApplication).container
    private val localImporter by lazy { LocalMediaImporter(application, container.dao, container.publisher, container.publication) }
    private val importStatus = MutableStateFlow<MediaImportStatus>(MediaImportStatus.Ready)
    internal val mediaImport = importStatus.asStateFlow()
    private val selectedImportFiles = MutableStateFlow<List<Uri>>(emptyList())
    internal val importSelection = selectedImportFiles.asStateFlow()
    private val selectedImportSoundtrack = MutableStateFlow<Uri?>(null)
    internal val importSoundtrack = selectedImportSoundtrack.asStateFlow()
    val jobs = container.queue.jobs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun observeDownload(id: String): Flow<DownloadJob?> = container.dao.observe(id).distinctUntilChanged()
    val preferences = container.preferences.state
    val platformPresets = container.preferences.platformPresets
    private val eventChannel = MutableSharedFlow<UiEvent>(extraBufferCapacity = 32)
    val events = eventChannel.asSharedFlow()
    val input = MutableStateFlow("")
    private suspend fun accepted(text: String) {
        if (input.value == text) input.value = ""
        eventChannel.emit(UiEvent.Accepted(text))
    }
    val busy = MutableStateFlow(false)
    val updating = MutableStateFlow(false)
    val inspecting = MutableStateFlow(false)
    val qualities = MutableStateFlow<AvailableQualities?>(null)
    val engineVersion = MutableStateFlow(container.engine.version())
    private var inspection: Job? = null
    val page = MutableStateFlow(0)
    val player = MutableStateFlow<DownloadJob?>(null)
    private var openingPlayback: Job? = null
    val storage = MutableStateFlow<StorageSummary?>(null)
    val exporting = MutableStateFlow(false)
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
    fun savePlatform(platform: String, enabled: Boolean) = viewModelScope.launch {
        try {
            container.preferences.savePlatform(platform, enabled)
            message(if (enabled) "Current quality and folder saved for $platform" else "$platform uses global defaults")
        }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { message("Could not save platform defaults") }
    }
    fun setPlatformQuality(platform: String, height: Int) = viewModelScope.launch {
        try {
            require(height in VideoQuality.defaults)
            container.preferences.updatePlatform(platform) { it.copy(qualityHeight = height) }
            message("Quality updated for $platform")
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { message("Could not save quality for $platform.") }
    }
    fun setPlatformFolder(platform: String, uri: Uri?) = viewModelScope.launch {
        try {
            val label = if (uri == null) DEFAULT_DESTINATION else validateFolder(uri)
            container.preferences.updatePlatform(platform) { it.copy(destinationTreeUri = uri?.toString(), destinationLabel = label) }
            message("New $platform downloads will save to $label")
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { message("Could not save that folder for $platform. Choose a writable folder.") }
    }
    fun refreshStorage() = viewModelScope.launch { storage.value = StorageManager(getApplication(), container.dao).summary() }
    internal fun selectImportFiles(files: List<Uri>) {
        if (importStatus.value == MediaImportStatus.Importing) return
        importStatus.value = MediaImportStatus.Ready
        selectedImportSoundtrack.value = null
        selectedImportFiles.value = files
    }
    internal fun selectImportSoundtrack(uri: Uri?) {
        if (importStatus.value != MediaImportStatus.Importing) selectedImportSoundtrack.value = uri
    }
    internal fun clearImportSelection() {
        if (importStatus.value == MediaImportStatus.Importing) return
        selectedImportFiles.value = emptyList()
        selectedImportSoundtrack.value = null
        importStatus.value = MediaImportStatus.Ready
    }
    internal fun importFiles(files: List<Uri>, options: DownloadOptions, soundtrack: Uri?) {
        if (importStatus.value == MediaImportStatus.Importing) return
        importStatus.value = MediaImportStatus.Importing
        viewModelScope.launch {
            try {
                val count = localImporter.importFiles(files, options, soundtrack)
                selectedImportSoundtrack.value = null
                importStatus.value = MediaImportStatus.Saved(count)
                refreshStorage()
            } catch (error: CancellationException) {
                importStatus.value = MediaImportStatus.Ready
                throw error
            } catch (error: Exception) {
                val detail = error.message?.take(240)?.takeUnless { "://" in it || "/data/" in it }
                importStatus.value = MediaImportStatus.Failed(
                    when (error) {
                        is SecurityException -> "SnapTok could not read a file. Choose it again in Files."
                        is IllegalArgumentException, is java.io.IOException ->
                            detail ?: "Could not import the selected files. Check their format and available storage."
                        else -> "Could not import the selected files. Check their format and available storage."
                    }
                )
            }
        }
    }
    fun cleanCache() = viewModelScope.launch {
        val bytes = container.queue.cleanTemporaryFiles(File(getApplication<Application>().cacheDir, "staging"))
        message("Cleared ${android.text.format.Formatter.formatFileSize(getApplication(), bytes)} of inactive temporary files")
        refreshStorage()
    }
    fun deleteFile(job: DownloadJob) = viewModelScope.launch {
        try {
            container.publication.withLock { withContext(NonCancellable) { StorageManager(getApplication(), container.dao).delete(job) } }
            message("File deleted"); refreshStorage()
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Could not delete the file. Check folder access, or delete it in Files.") }
    }
    fun exportMedia(job: DownloadJob, startSeconds: Long, endSeconds: Long?, audio: Boolean) = viewModelScope.launch {
        if (exporting.value) return@launch
        exporting.value = true
        val id = UUID.randomUUID().toString()
        val file = File(getApplication<Application>().cacheDir, "export-$id.${if (audio) "m4a" else "mp4"}")
        try {
            require(job.mediaUri != null) { "Saved file unavailable" }
            MediaTools.export(getApplication(), job.mediaUri.toUri(), file, Math.multiplyExact(startSeconds, 1000L), endSeconds?.let { Math.multiplyExact(it, 1000L) }, audio)
            val newJob = job.exportCopy(id, audio)
            container.publication.withLock { withContext(NonCancellable) {
                container.publisher.publishExport(container.dao, newJob, DownloadedVideo(file, newJob.title, audioOnly = audio))
            } }
            message("Export saved · ${newJob.destinationLabel}")
        } catch (e: CancellationException) { throw e }
        catch (e: ExportCleanupException) { message(e.message!!) }
        catch (_: Exception) { message("Could not export this media. Check the time range and that an audio track exists.") }
        finally { withContext(NonCancellable + Dispatchers.IO) { file.delete() }; exporting.value = false }
    }
    fun enqueueSelection(text: String, quality: Int?, indices: Set<Int>, audio: Boolean, batch: Boolean,
                         photoOverride: DownloadOptions? = null) = viewModelScope.launch {
        if (busy.value) return@launch
        busy.value = true
        try {
            val batchLinks = if (batch) parseBatch(text) else null
            val links = batchLinks?.links ?: listOf(VideoLink.parse(text))
            val chosen = if (batch) setOf(1) else indices.ifEmpty { setOf(1) }
            val note = batchLinks?.skippedNote().orEmpty()
            var count = 0; var last = ""
            for (link in links) for (index in chosen.sorted()) {
                val defaults = container.preferences.optionsFor(link.url)
                val photo = photoOverride?.takeIf { !batch && !audio && canContainPhotoPost(link.url) } ?: defaults
                val options = defaults.copy(qualityHeight = quality ?: defaults.qualityHeight, itemIndex = index, audioOnly = audio,
                    photoMode = photo.photoMode, slideSeconds = photo.slideSeconds, slideMusic = photo.slideMusic)
                last = container.queue.enqueue(link.url, options); count++
                if (links.size == 1 && chosen.size == 1 && last == "Already saved") {
                    val existing = container.dao.findRequest(downloadRequestKey(link.url, options))
                    accepted(text)
                    eventChannel.emit(UiEvent.Message("Already saved$note", existing?.id))
                    return@launch
                }
            }
            accepted(text)
            message((if (count == 1) last else "$count links processed. Existing saves were kept.") + note)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message(e.message ?: "Could not queue these links") }
        finally { busy.value = false }
    }

    init {
        viewModelScope.launch {
            var previous: Map<String, String>? = null
            container.queue.jobs.collect { current ->
                val old = previous
                previous = current.associate { it.id to it.status }
                if (old != null) current.forEach { job ->
                    if (!job.requestKey.startsWith("import:") && old[job.id] != job.status && job.status in listOf(JobStatus.SAVED, JobStatus.FAILED))
                        message(if (job.status == JobStatus.SAVED) "Download complete · ${job.destinationLabel}" else job.error ?: "Download failed")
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
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message(if (e is IllegalArgumentException) e.message.orEmpty() else "Could not schedule the download. Reopen SnapTok to recover the queue.") }
        finally { busy.value = false }
    }
    fun invalidateQualities() { inspection?.cancel(); qualities.value = null; inspecting.value = false }
    fun inspect(text: String) {
        val previous = inspection
        previous?.cancel()
        qualities.value = null
        inspection = viewModelScope.launch {
            previous?.join()
            inspecting.value = true
            try { qualities.value = container.engine.inspect(VideoLink.parse(text).url) }
            catch (_: TimeoutCancellationException) { message("Checking qualities timed out. You can still try Best available.") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(if (e is IllegalArgumentException) e.message.orEmpty() else "Could not check available qualities. You can still try Best available.") }
            finally { inspecting.value = false }
        }
    }
    fun setDefaultQuality(height: Int) = changeSettings { it.copy(options = it.options.copy(qualityHeight = height)) }
    fun changeSettings(transform: (DownloadSettings) -> DownloadSettings) = viewModelScope.launch {
        try { container.preferences.update(transform); container.notifications.refreshPreferences() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Could not save this preference. Please try again.") }
    }
    fun chooseFolder(uri: Uri) = viewModelScope.launch {
        try {
            val label = validateFolder(uri)
            container.preferences.update { it.copy(options = it.options.copy(destinationTreeUri = uri.toString(), destinationLabel = label)) }
            message("New downloads will save to $label")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("That folder is not writable. Choose a subfolder in Movies or Downloads.") }
    }
    private suspend fun validateFolder(uri: Uri): String = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        FolderStorage(context).labelAndValidate(uri)
    }
    fun resetFolder() = changeSettings { it.copy(options = it.options.copy(destinationTreeUri = null, destinationLabel = DEFAULT_DESTINATION)) }
    fun retry(id: String) = viewModelScope.launch {
        try { container.queue.retry(id) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Could not schedule a retry. Reopen SnapTok.") }
    }
    fun retryWithFolder(id: String, uri: Uri?) = viewModelScope.launch {
        val label = try { if (uri == null) DEFAULT_DESTINATION else validateFolder(uri) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) {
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
        try { message(action()) }
        catch (error: CancellationException) { throw error }
        catch (error: IllegalArgumentException) { message(error.message ?: "Could not retry this download.") }
        catch (_: Exception) { message("Could not schedule a retry. Reopen SnapTok.") }
    }
    fun cancel(id: String) = viewModelScope.launch {
        try { container.queue.cancel(id) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Could not cancel. Check download history.") }
    }
    fun removeHistory(id: String) = viewModelScope.launch {
        try {
            if (container.dao.removeFinished(id) > 0) message("Removed from history. Saved file kept.")
            else message("Could not remove this entry. Delete its partial files first, or wait for the download to finish.")
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Could not remove this entry. Please try again.") }
    }
    fun retryInCurrentFolder(job: DownloadJob) = if (job.requestKey.startsWith("export:")) {
        viewModelScope.launch { message("Export again from the original file.") }
    } else enqueue(job.url, container.preferences.optionsFor(job.url).copy(itemIndex = job.itemIndex, audioOnly = job.audioOnly))
    fun updateEngine() = viewModelScope.launch {
        if (updating.value) return@launch
        updating.value = true
        try {
            engineVersion.value = container.engine.update()
            message("Download engine is up to date")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Engine update failed. Check your connection and try again.") }
        finally { updating.value = false }
    }
}
