package app.snaptok

import android.app.Application
import android.content.Context
import androidx.core.net.toUri
import androidx.room.Room
import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.data.DownloadDatabase
import app.snaptok.data.DownloadQueue
import app.snaptok.data.AndroidDownloadScheduler
import app.snaptok.data.DownloadPreferences
import app.snaptok.data.MIGRATION_1_2
import app.snaptok.data.MIGRATION_2_3
import app.snaptok.data.MIGRATION_3_4
import app.snaptok.download.DownloadNotifications
import app.snaptok.download.GalleryPublisher
import app.snaptok.download.YtDlpEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

class SnapTokApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
    override fun onCreate() {
        super.onCreate()
        container.scope.launch {
            // Database-first enqueue is recoverable if the process stopped before scheduling.
            runCatching {
                container.publication.withLock {
                    for (job in container.dao.incomplete()) {
                        if (job.requestKey.startsWith("import:")) {
                            container.dao.failUnfinished(job.id, PublicPreviewPolicy.IMPORT_INTERRUPTED)
                        }
                    }
                }
                container.queue.reconcile()
            }
        }
    }
}
class AppContainer(context: Context) {
    val publication = kotlinx.coroutines.sync.Mutex()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database = Room.databaseBuilder(context, DownloadDatabase::class.java, "downloads.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
    val dao = database.downloads()
    val preferences = DownloadPreferences(context)
    val queue = DownloadQueue(dao, AndroidDownloadScheduler(context, dao), { preferences.snapshot().options },
        { uri -> try { context.contentResolver.openFileDescriptor(uri.toUri(), "r")?.use { true } ?: false } catch (_: Exception) { false } },
        platformOptions = { url -> preferences.optionsFor(url) })
    val engine = YtDlpEngine(context)
    val publisher = GalleryPublisher(context)
    val notifications = DownloadNotifications(context, preferences)
}
