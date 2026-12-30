package app.snaptok.update

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.snaptok.BuildConfig
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface AppUpdateState {
    data class Check(val message: String? = null, val canRetry: Boolean = false) : AppUpdateState
    data object Checking : AppUpdateState
    data class Available(val update: PreviewUpdate, val message: String? = null) : AppUpdateState
    data class Downloading(val update: PreviewUpdate, val progress: StateFlow<Long>) : AppUpdateState
    data class Ready(val update: PreviewUpdate, val apk: File, val message: String? = null) : AppUpdateState
    data object OpeningInstaller : AppUpdateState
}

internal class AppUpdateViewModel(application: Application, private val feed: PreviewUpdateFeed) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, PreviewUpdateFeed())

    private val installer = PreviewApkInstaller(application)
    private val directory = File(application.cacheDir, "app-updates")
    private val current = MutableStateFlow<AppUpdateState>(AppUpdateState.Check())
    val state = current.asStateFlow()
    private var downloadJob: Job? = null

    fun check() {
        if (current.value !is AppUpdateState.Check && current.value !is AppUpdateState.Available) return
        current.value = AppUpdateState.Checking
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { cleanExpiredUpdates() }
                current.value = when (val result = feed.check(BuildConfig.VERSION_CODE.toLong(), Build.VERSION.SDK_INT)) {
                    PreviewUpdateCheck.UpToDate -> AppUpdateState.Check("You’re up to date.")
                    is PreviewUpdateCheck.Incompatible -> AppUpdateState.Check(
                        "Version ${result.versionName} requires Android API level ${result.minSdk} or higher. " +
                            "Your device is on API level ${Build.VERSION.SDK_INT}.",
                    )
                    is PreviewUpdateCheck.Available -> AppUpdateState.Available(result.update)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                current.value = AppUpdateState.Check(
                    updateError(error, "Could not check for an app update. Try again."),
                    canRetry = true,
                )
            }
        }
    }

    fun download() {
        val available = current.value as? AppUpdateState.Available ?: return
        val update = available.update
        val progress = MutableStateFlow(0L)
        current.value = AppUpdateState.Downloading(update, progress.asStateFlow())
        var launchedJob: Job? = null
        launchedJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val apk = File(directory, "preview-${update.versionCode}-${UUID.randomUUID()}.apk")
            var keep = false
            try {
                withContext(Dispatchers.IO) {
                    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not create update directory")
                }
                feed.download(update, apk) { bytes -> progress.value = bytes }
                withContext(Dispatchers.IO) { installer.verify(apk, update.versionCode, update.sha256) }
                if (downloadJob === launchedJob) {
                    current.value = AppUpdateState.Ready(update, apk)
                    keep = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (downloadJob === launchedJob) {
                    current.value = available.copy(message = updateError(error, "Could not download the update. Try again."))
                }
            } finally {
                if (downloadJob === launchedJob) downloadJob = null
                if (!keep) withContext(NonCancellable + Dispatchers.IO) { apk.delete() }
            }
        }
        downloadJob = launchedJob
        launchedJob.start()
    }

    fun deferUpdate() {
        if (current.value is AppUpdateState.Available) current.value = AppUpdateState.Check()
    }

    fun cancelDownload() {
        val downloading = current.value as? AppUpdateState.Downloading ?: return
        val job = downloadJob
        downloadJob = null
        job?.cancel()
        current.value = AppUpdateState.Available(downloading.update, message = "Update download cancelled.")
    }

    suspend fun installIntent(): Intent? {
        val ready = current.value as? AppUpdateState.Ready ?: return null
        current.value = AppUpdateState.OpeningInstaller
        try {
            if (withContext(Dispatchers.IO) { !ready.apk.isFile }) {
                current.value = AppUpdateState.Available(ready.update, message = "The downloaded update is unavailable. Download it again.")
                return null
            }
            val allowInstall = installer.canInstallPackages()
            val intent = if (allowInstall) withContext(Dispatchers.IO) {
                installer.installIntent(ready.apk, ready.update.versionCode, ready.update.sha256)
            } else installer.permissionIntent()
            current.value = ready.copy(message = if (allowInstall) null else "Allow installs from SnapTok in Android settings, then return and tap Install update.")
            return intent
        } catch (error: CancellationException) {
            current.value = ready
            throw error
        } catch (error: Exception) {
            val message = updateError(error, "Android could not prepare the app update.")
            if (error is PreviewInstallException && error.discardApk) {
                current.value = AppUpdateState.Available(ready.update, message)
                withContext(NonCancellable + Dispatchers.IO) { ready.apk.delete() }
            } else {
                current.value = ready.copy(message = message)
            }
            return null
        }
    }

    fun installerUnavailable() {
        val ready = current.value as? AppUpdateState.Ready ?: return
        current.value = ready.copy(message = "Android could not open the installer. Check your device's app installation settings and try again.")
    }

    fun discard() {
        val ready = current.value as? AppUpdateState.Ready ?: return
        current.value = AppUpdateState.Available(ready.update)
        viewModelScope.launch(Dispatchers.IO) { ready.apk.delete() }
    }

    private fun cleanExpiredUpdates() {
        cleanExpiredUpdates(directory)
    }

    private fun updateError(error: Exception, fallback: String) = when (error) {
        is PreviewUpdateException, is PreviewInstallException -> error.message ?: fallback
        else -> fallback
    }

    companion object {
        fun cleanExpiredUpdates(cacheDir: File) {
            val dir = if (cacheDir.name == "app-updates") cacheDir else File(cacheDir, "app-updates")
            val oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            dir.listFiles()?.forEach { file ->
                val build = file.name.substringAfter("preview-", "").substringBefore('-').toLongOrNull()
                if (file.isFile && (build == null || build <= BuildConfig.VERSION_CODE || file.lastModified() < oldest)) {
                    file.delete()
                }
            }
        }
    }
}
