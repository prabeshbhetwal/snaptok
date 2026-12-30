package app.snaptok

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.core.net.toUri
import androidx.room.Room
import app.snaptok.core.Entitlements
import app.snaptok.core.FullAccessEntitlements
import app.snaptok.data.AndroidDownloadScheduler
import app.snaptok.data.DOWNLOAD_DATABASE
import app.snaptok.data.DownloadDatabase
import app.snaptok.data.DownloadPreferences
import app.snaptok.data.DownloadQueue
import app.snaptok.data.MIGRATION_1_2
import app.snaptok.data.MIGRATION_2_3
import app.snaptok.data.MIGRATION_3_4
import app.snaptok.data.MIGRATION_4_5
import app.snaptok.data.MIGRATION_5_6
import app.snaptok.download.DownloadNotifications
import app.snaptok.download.GalleryPublisher
import app.snaptok.download.YtDlpEngine
import app.snaptok.security.CookieVault
import app.snaptok.ui.SavedMediaCache
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

class SnapTokApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) SavedMediaCache.evictAll()
    }

    override fun onCreate() {
        super.onCreate()
        container.scope.launch {
            // Sweep any orphaned plaintext temp cookies, interrupted exports, or expired update APKs left by a prior crash.
            runCatching { container.cookieVault.sweepStaleTempFiles(cacheDir) }
            runCatching { container.exportLock.withLock {
                app.snaptok.data.StorageManager.cleanOrphanedExports(cacheDir, minAgeMs = 60_000L)
            } }
            runCatching { app.snaptok.update.AppUpdateViewModel.cleanExpiredUpdates(cacheDir) }
            // Database-first enqueue is recoverable if the process stopped before scheduling.
            runCatching {
                container.publication.withLock {
                    container.dao.recoverDeletions("Deletion was interrupted. Check the remaining files before trying again.")
                    for (job in container.dao.incomplete()) {
                        if (job.requestKey.startsWith("import:")) {
                            container.dao.failUnfinished(job.id, "That earlier local import was interrupted.")
                        }
                    }
                }
                container.queue.reconcile()
                container.queue.cleanTemporaryFiles(java.io.File(cacheDir, "staging"))
            }
        }
    }
}

class AppContainer(context: Context) {
    val publication = kotlinx.coroutines.sync.Mutex()
    val exportLock = kotlinx.coroutines.sync.Mutex()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database = Room.databaseBuilder(context, DownloadDatabase::class.java, DOWNLOAD_DATABASE)
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
        .build()
    val dao = database.downloads()
    val preferences = DownloadPreferences(context)
    val cookieVault = CookieVault(context)
    val entitlements: Entitlements = FullAccessEntitlements
    val isLowRamDevice: Boolean = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true

    val queue = DownloadQueue(
        dao = dao,
        scheduler = AndroidDownloadScheduler(context, dao),
        defaultOptions = { preferences.snapshot().options },
        fileExists = { uri ->
            try {
                context.contentResolver.openFileDescriptor(uri.toUri(), "r")?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
        },
        allowAnyHttps = { preferences.snapshot().allowAnyHttps },
        allowPlaylists = { true },
        skipDuplicates = { preferences.snapshot().skipDuplicates },
        platformOptions = { url -> preferences.optionsFor(url) },
    )
    val engine = YtDlpEngine(
        context = context,
        cookieVault = cookieVault,
        cookiesEnabled = { preferences.snapshot().options.useCookies },
        maxConcurrency = {
            if (isLowRamDevice) 1 else preferences.snapshot().parallelDownloads.coerceIn(1, 3)
        },
    )
    val publisher = GalleryPublisher(context)
    val notifications = DownloadNotifications(context, preferences)
}
