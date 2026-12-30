package app.snaptok.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.snaptok.SnapTokApplication
import app.snaptok.data.*
import app.snaptok.runBounded
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** A cancelled attempt keeps running until its native process stops, often after Retry has started the next one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class CancelThenRetryTest {
    private lateinit var db: DownloadDatabase
    private lateinit var context: Context
    private lateinit var queue: DownloadQueue
    private val dao get() = db.downloads()
    private val published = mutableListOf<String>()
    private val publisher = object : VideoPublisher {
        override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
            published += video.title
            return "content://media/external_primary/video/media/${published.size}"
        }
    }
    private val scheduler = object : DownloadScheduler {
        override suspend fun schedule(id: String, replace: Boolean) = Unit
        override suspend fun cancel(id: String) = Unit
    }

    /** Ignores cancellation until [release] completes, then does what [finish] says. */
    private class SlowEngine(private val title: String, private val finish: () -> Unit = {}) : DownloadEngine {
        val started = CompletableDeferred<File>()
        val release = CompletableDeferred<Unit>()
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
            directory.mkdirs()
            File(directory, "video.mp4.part").writeText(title)
            progress(35)
            started.complete(directory)
            withContext(NonCancellable) { release.await() }
            finish()
            return DownloadedVideo(File(directory, "video.mp4"), title)
        }
    }

    private val engines = mutableListOf<SlowEngine>()
    private fun slowEngine(title: String, finish: () -> Unit = {}) = SlowEngine(title, finish).also { engines += it }

    /** Releases every engine at the end, so a failed assertion is reported instead of waiting for them. */
    private fun scenario(block: suspend CoroutineScope.() -> Unit) = runBounded {
        try { block() } finally { engines.forEach { it.release.complete(Unit) } }
    }

    @Before fun setup() = runBounded {
        val app = ApplicationProvider.getApplicationContext<SnapTokApplication>()
        context = app
        // Startup removes staging folders of jobs missing from the app's own database, and this job is in another one.
        app.container.scope.coroutineContext.job.children.toList().joinAll()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        queue = DownloadQueue(dao, scheduler)
        dao.insert(DownloadJob(ID, "https://www.tiktok.com/@author/video/1234567890"))
        Unit
    }
    @After fun teardown() {
        db.close()
        File(context.cacheDir, "staging/$ID").deleteRecursively()
    }

    private suspend fun runWorker(engine: DownloadEngine): ListenableWorker.Result =
        TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to ID)).build()
            .execute(dao, engine, publisher, false, attempts = queue.attempts)

    private fun lateFinish(finish: () -> Unit, stop: Boolean) = scenario {
        val first = slowEngine("first", finish)
        val second = slowEngine("second")
        val oldAttempt = launch { runWorker(first) }
        val oldStaging = first.started.await()
        queue.cancel(ID)
        if (stop) oldAttempt.cancel()
        queue.retry(ID)
        val newAttempt = async { runWorker(second) }
        val newStaging = second.started.await()
        assertNotEquals(oldStaging, newStaging)

        first.release.complete(Unit)
        oldAttempt.join()
        assertEquals("The retry keeps its state", JobStatus.DOWNLOADING, dao.get(ID)!!.status)
        assertNull(dao.get(ID)!!.error)
        assertEquals("second", File(newStaging, "video.mp4.part").readText())
        assertFalse("The old attempt clears its own staging", oldStaging.exists())
        assertTrue(published.isEmpty())

        second.release.complete(Unit)
        assertEquals(ListenableWorker.Result.success(), newAttempt.await())
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertEquals(listOf("second"), published)
    }

    @Test fun replacedAttemptClearsOnlyItsOwnBackgroundNotification() = scenario {
        val app = context as SnapTokApplication
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        fun progressIds() = manager.activeNotifications.mapNotNull { it.notification.extras.getString("workId") }.toSet()
        fun worker() = TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to ID)).build()
        fun start(worker: DownloadWorker, engine: SlowEngine) = launch {
            worker.execute(dao, engine, publisher, foreground = true,
                promoteForeground = { throw IllegalStateException("Foreground service quota reached") },
                attempts = queue.attempts)
        }
        val old = worker()
        val first = slowEngine("first")
        val oldRun = start(old, first)
        first.started.await()
        assertEquals(setOf(old.id.toString()), progressIds())
        queue.cancel(ID)
        queue.retry(ID)
        val retry = worker()
        val second = slowEngine("second")
        val newRun = start(retry, second)
        second.started.await()
        first.release.complete(Unit)
        oldRun.join()
        assertEquals(setOf(retry.id.toString()), progressIds())
        second.release.complete(Unit)
        newRun.join()
        assertTrue(progressIds().isEmpty())
    }

    @Test fun lateStopLeavesTheRetryRunning() = lateFinish({ throw CancellationException("Stopped") }, stop = true)
    @Test fun lateTemporaryFailureLeavesTheRetryRunning() = lateFinish({ throw IOException("Connection reset") }, stop = false)
    @Test fun latePermanentFailureLeavesTheRetryRunning() = lateFinish({ throw IOException("Video is private") }, stop = true)
    @Test fun lateSuccessIsNotPublishedOverTheRetry() = lateFinish({}, stop = false)

    @Test fun lateFailureBeforeTheRetryStartsLeavesItQueuedAndRunnable() = scenario {
        val first = slowEngine("first") { throw IOException("Video is private") }
        val oldAttempt = launch { runWorker(first) }
        first.started.await()
        queue.cancel(ID)
        queue.retry(ID)
        first.release.complete(Unit)
        oldAttempt.join()
        assertEquals(JobStatus.QUEUED, dao.get(ID)!!.status)
        runWorker(slowEngine("second").also { it.release.complete(Unit) })
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
    }

    @Test fun retryOfARunningJobDoesNotDetachItsAttempt() = scenario {
        val engine = slowEngine("first")
        val attempt = launch { runWorker(engine) }
        engine.started.await()
        queue.retry(ID)
        engine.release.complete(Unit)
        attempt.join()
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
    }

    @Test fun resumedWorkWaitsForTheInterruptedRunToStop() = scenario {
        val first = slowEngine("first") { throw CancellationException("Constraint lost") }
        val second = slowEngine("second").also { it.release.complete(Unit) }
        val interrupted = launch { runWorker(first) }
        first.started.await()
        interrupted.cancel()
        val resumed = async(start = CoroutineStart.UNDISPATCHED) { runWorker(second) }
        delay(200)
        assertFalse("Both runs would share one job", second.started.isCompleted)
        first.release.complete(Unit)
        resumed.await()
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertEquals(listOf("second"), published)
    }

    private companion object { const val ID = "cancel-retry-job" }
}
