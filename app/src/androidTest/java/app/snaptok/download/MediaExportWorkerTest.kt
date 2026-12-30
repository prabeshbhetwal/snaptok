package app.snaptok.download

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.snaptok.SnapTokApplication
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.loadSortMetadata
import app.snaptok.ui.MainActivity
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class MediaExportWorkerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val container get() = (context.applicationContext as SnapTokApplication).container
    private val dao get() = container.dao
    private val work get() = WorkManager.getInstance(context)

    private suspend fun finished(id: UUID): WorkInfo = withTimeout(60_000) {
        work.getWorkInfoByIdFlow(id).filterNotNull().first { it.state.isFinished }
    }

    @Test fun libraryCanCancelAWaitingExportWithoutLeavingAReceipt(): Unit = runBlocking {
        val device = UiDevice.getInstance(instrumentation)
        val request = OneTimeWorkRequestBuilder<MediaExportWorker>()
            .setInitialDelay(30, TimeUnit.MINUTES).build()
        val cancel = By.text("Cancel export")
        try {
            work.enqueueUniqueWork(MediaExportWorker.NAME, ExistingWorkPolicy.KEEP, request).result.get()
            assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfoById(request.id).get()?.state)
            context.startActivity(Intent(context, MainActivity::class.java).putExtra("showLibrary", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            requireNotNull(device.wait(Until.findObject(cancel), 10_000)).click()
            assertEquals(WorkInfo.State.CANCELLED, finished(request.id).state)
            assertTrue(device.wait(Until.gone(cancel), 10_000))
            assertNull(dao.get(request.id.toString()))
        } finally {
            work.cancelWorkById(request.id).result.get()
        }
    }

    @Test fun queuedTrimPublishesOneVerifiedCopyAndLeavesTheOriginalIntact(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val input = File(context.cacheDir, "source-$id.mp4")
        val bytes = instrumentation.context.assets.open("sample-av.mp4").use { it.readBytes() }
        input.writeBytes(bytes)
        val original = DownloadJob(id, "snaptok:import", title = "Test export", requestKey = "import:$id",
            status = JobStatus.SAVED, mediaUri = Uri.fromFile(input).toString())
        var outputId: UUID? = null
        try {
            assertNotEquals(-1L, dao.insert(original))
            val request = MediaExportWorker.enqueue(context, original, 125, 1125, false)
            outputId = request
            assertEquals(WorkInfo.State.SUCCEEDED, finished(request).state)
            val copy = requireNotNull(dao.get(request.toString()))
            assertEquals(JobStatus.SAVED, copy.status)
            assertEquals("export:$request", copy.requestKey)
            val uri = requireNotNull(copy.mediaUri)
            assertNotEquals(original.mediaUri, uri)
            MediaMetadataRetriever().use {
                it.setDataSource(context, Uri.parse(uri))
                assertTrue(it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 600L..1500L)
            }
            val stats = loadSortMetadata(context, dao, listOf(uri), needDuration = true).getValue(uri)
            assertTrue(requireNotNull(stats.sizeBytes) > 0)
            assertTrue(requireNotNull(stats.durationMs) in 600L..1500L)
            assertEquals(stats, dao.mediaStats().single { it.uri == uri })
            assertArrayEquals(bytes, input.readBytes())
            assertEquals(original, dao.get(id))
        } finally {
            outputId?.let { request ->
                val key = request.toString()
                dao.get(key)?.mediaUri?.let { container.publisher.remove(it) }
                dao.removeFinished(key)
            }
            dao.removeFinished(id)
            dao.pruneStats()
            input.delete()
        }
    }

    @Test fun missingOriginalCannotPublishFromAReplacementEntry(): Unit = runBlocking {
        val id = UUID.randomUUID().toString()
        val source = DownloadJob(id, "snaptok:import", status = JobStatus.SAVED, mediaUri = "content://fixture/original",
            requestKey = "import:$id")
        try {
            assertNotEquals(-1L, dao.insert(source.copy(mediaUri = "content://fixture/replacement")))
            val request = MediaExportWorker.enqueue(context, source, 0, null, true)
            val result = finished(request)
            assertEquals(WorkInfo.State.FAILED, result.state)
            assertEquals(MediaExportWorker.SOURCE_CHANGED, result.outputData.getString("message"))
            assertNull(dao.get(request.toString()))
        } finally { dao.removeFinished(id) }
    }
}
