package app.snaptok.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import androidx.work.testing.TestListenableWorkerBuilder
import app.snaptok.SnapTokApplication
import app.snaptok.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class DownloadWorkerTest {
    private lateinit var db: DownloadDatabase
    private lateinit var context: Context
    private val job = DownloadJob("test-job", "https://www.tiktok.com/@author/video/1234567890")
    @Before fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        db.downloads().insert(job)
        Unit
    }
    @After fun teardown() { db.close() }
    private fun worker(attempt: Int = 0) = TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to job.id), runAttemptCount = attempt).build()
    private fun engine(error: Exception? = null) = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
            if (error != null) throw error
            return DownloadedVideo(File(directory, "video.mp4"), "Example video")
        }
    }
    private val publisher = object : VideoPublisher {
        override suspend fun publish(job: DownloadJob, video: DownloadedVideo) = "content://media/external/video/media/1"
    }
    private fun photoEngine() = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
            DownloadedVideo(File(directory, "one.jpg"), "Album", photo = true, place = ItemPlace("TikTok:1234567890", "", 1, 2),
                extraOutputs = listOf(DownloadedVideo(File(directory, "two.jpg"), "Photo 2", photo = true, place = ItemPlace("TikTok:1234567890", "", 2, 2))))
    }
    @Test fun waitingForADownloadSlotDoesNotStartOrPromoteTheWorker() = runBlocking {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = object : DownloadEngine by engine() {
            override suspend fun <T> withDownloadPermit(block: suspend () -> T): T {
                entered.complete(Unit)
                release.await()
                return block()
            }
        }
        var promoted = false
        val work = launch { worker().execute(db.downloads(), source, publisher, foreground = true, promoteForeground = { promoted = true }) }
        entered.await()
        assertEquals(JobStatus.QUEUED, db.downloads().get(job.id)?.status)
        assertFalse(promoted)
        release.complete(Unit)
        work.join()
        assertTrue(promoted)
        assertEquals(JobStatus.SAVED, db.downloads().get(job.id)?.status)
    }

    @Test fun successRequiresPublisherReceipt() = runBlocking {
        worker().execute(db.downloads(), engine(), publisher, false)
        val saved = db.downloads().get(job.id)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals("content://media/external/video/media/1", saved.mediaUri)
        assertEquals("Example video", saved.title)
    }
    @Test fun transientFailureRetriesThenStops() = runBlocking {
        val dao = db.downloads()
        val interruptedTransfer = engine(IOException("Connection reset"))
        // WorkManager has previously rescheduled this request while waiting for constraints.
        repeat(2) { index ->
            assertEquals(ListenableWorker.Result.retry(), worker(5 + index).execute(dao, interruptedTransfer, publisher, false))
            assertEquals(JobStatus.RETRYING, dao.get(job.id)!!.status)
            assertEquals(index + 1, dao.get(job.id)!!.attempts)
        }
        worker(7).execute(dao, interruptedTransfer, publisher, false)
        assertEquals(JobStatus.FAILED, dao.get(job.id)!!.status)
        assertEquals(3, dao.get(job.id)!!.attempts)
    }
    @Test fun temporarilyUnavailableSourceSavesOnAutomaticRetry() = runBlocking {
        val dao = db.downloads()
        val unavailable = IOException("Unable to download webpage: HTTP Error 503: Service Unavailable")

        assertEquals(ListenableWorker.Result.retry(), worker().execute(dao, engine(unavailable), publisher, false))
        val retrying = dao.get(job.id)!!
        assertEquals(JobStatus.RETRYING, retrying.status)
        assertEquals(1, retrying.attempts)
        assertNull(retrying.mediaUri)

        assertEquals(ListenableWorker.Result.success(), worker(1).execute(dao, engine(), publisher, false))
        val saved = dao.get(job.id)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(2, saved.attempts)
        assertEquals("content://media/external/video/media/1", saved.mediaUri)
        assertNull(saved.error)
    }
    @Test fun permanentFailureDoesNotRetry() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), worker().execute(db.downloads(), engine(IOException("Video is private")), publisher, false))
        assertEquals(JobStatus.FAILED, db.downloads().get(job.id)!!.status)
    }
    @Test fun cancelledJobNeverCallsExtractor() = runBlocking {
        db.downloads().cancel(job.id)
        worker().execute(db.downloads(), engine(IllegalStateException("Must not run")), publisher, false)
        assertEquals(JobStatus.CANCELLED, db.downloads().get(job.id)!!.status)
    }
    @Test fun failedPublicationNeverMarksSaved() = runBlocking {
        val failPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String { throw IOException("No space left on device") }
        }
        worker().execute(db.downloads(), engine(), failPublisher, false)
        assertEquals(JobStatus.FAILED, db.downloads().get(job.id)!!.status)
        assertNull(db.downloads().get(job.id)!!.mediaUri)
    }
    @Test fun laterAlbumFailureRollsBackDurablePublishedReceipt() = runBlocking {
        val uri = "content://media/external/images/media/1"
        val visible = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val failPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                if (visible.isNotEmpty()) {
                    assertEquals(listOf(uri), db.downloads().get(this@DownloadWorkerTest.job.id)!!.outputs().map { it.uri })
                    throw IOException("No space left on device")
                }
                visible += uri
                return uri
            }
            override suspend fun remove(uri: String) { visible.remove(uri); removed += uri }
        }
        worker().execute(db.downloads(), photoEngine(), failPublisher, false)
        val failed = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertNull(failed.mediaUri)
        assertTrue(failed.outputs().isEmpty())
        assertTrue(visible.isEmpty())
        assertEquals(listOf(uri), removed)
        assertEquals(1, db.downloads().removeFinished(job.id))
    }
    @Test fun cancelledPublicationFailureStillRecordsFailedAfterRollback() = runBlocking {
        val uri = "content://media/external/images/media/1"
        val visible = mutableListOf<String>()
        val removed = mutableListOf<String>()
        lateinit var execution: Job
        val failPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                if (visible.isNotEmpty()) {
                    execution.cancel()
                    throw IOException("No space left on device")
                }
                visible += uri
                return uri
            }
            override suspend fun remove(uri: String) { visible.remove(uri); removed += uri }
        }
        execution = launch(start = CoroutineStart.LAZY) {
            worker().execute(db.downloads(), photoEngine(), failPublisher, false)
        }
        execution.start()
        execution.join()
        assertTrue(execution.isCancelled)
        assertEquals(listOf(uri), removed)
        assertTrue(visible.isEmpty())
        val failed = db.downloads().get(job.id)!!
        assertTrue(failed.outputs().isEmpty())
        assertNull(failed.mediaUri)
        assertEquals(JobStatus.FAILED, failed.status)
    }
    @Test fun deniedRollbackRetainsReceiptUntilExplicitCleanup() = runBlocking {
        val uri = "content://media/external/images/media/1"
        var published = false
        var allowCleanup = false
        val removed = mutableListOf<String>()
        val failPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                if (published) throw IOException("No space left on device")
                published = true
                return uri
            }
            override suspend fun remove(uri: String) {
                if (!allowCleanup) throw SecurityException("Folder access revoked")
                removed += uri
            }
        }
        worker().execute(db.downloads(), photoEngine(), failPublisher, false)
        val failed = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals(listOf(uri), failed.outputs().map { it.uri })
        assertTrue(failed.error!!.contains("Delete partial files"))
        assertEquals(failed.outputs(), failed.unfinishedOutputs())
        assertEquals(0, db.downloads().removeFinished(job.id))
        try {
            StorageManager(context, db.downloads(), DownloadQueue(db.downloads(), AndroidDownloadScheduler(context, db.downloads())), failPublisher).delete(failed)
            fail("Denied cleanup must retain the receipt")
        } catch (_: SecurityException) { }
        assertEquals(listOf(uri), db.downloads().get(job.id)!!.outputs().map { it.uri })
        allowCleanup = true
        StorageManager(context, db.downloads(), DownloadQueue(db.downloads(), AndroidDownloadScheduler(context, db.downloads())), failPublisher).delete(failed)
        assertEquals(listOf(uri), removed)
        assertNull(db.downloads().get(job.id))
    }
    @Test fun retryPreservesADistinctPartialAlreadyVisibleInTheGallery() = runBlocking {
        val partial = MediaOutput("content://media/external/images/media/old", "image/jpeg", "Old partial", unfinished = true, place = ItemPlace("TikTok:1234567890", "", 1, 2))
        db.downloads().outputs(job.id, encodeOutputs(listOf(partial)))
        db.downloads().failed(job.id, JobStatus.FAILED, "Cleanup needed")
        assertEquals(1, db.downloads().reset(job.id))
        assertEquals(1, db.downloads().cancel(job.id))
        assertEquals(0, db.downloads().removeFinished(job.id))
        assertEquals(1, db.downloads().reset(job.id))
        val removed = mutableListOf<String>()
        val retryPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                assertTrue("Existing files must outlive publication", removed.isEmpty())
                return "content://media/external/images/media/${job.id}"
            }
            override suspend fun remove(uri: String) {
                assertEquals(JobStatus.SAVED, db.downloads().get(this@DownloadWorkerTest.job.id)!!.status)
                removed += uri
            }
        }
        worker().execute(db.downloads(), photoEngine(), retryPublisher, false)
        val saved = db.downloads().get(job.id)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(3, saved.outputs().size)
        assertEquals(partial.copy(kept = true, unfinished = false), saved.outputs().last())
        assertTrue(removed.isEmpty())
    }
    private fun incompleteEngine(cause: IOException) = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
            DownloadedVideo(File(directory, "one.jpg"), "Post", photo = true, sourceId = "Instagram:fixture",
                extraOutputs = listOf(DownloadedVideo(File(directory, "three.mp4"), "3/3 · Post", place = ItemPlace("Instagram:fixture", "Instagram:three", 3, 3))),
                incomplete = IncompletePost("2 of 3 items were saved. Missing: item 2.", cause), place = ItemPlace("Instagram:fixture", "Instagram:one", 1, 3))
    }
    /** The same post as [incompleteEngine], with its second item. */
    private fun completeEngine() = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
            val partial = incompleteEngine(IOException()).download(job, directory, progress)
            val second = DownloadedVideo(File(directory, "two.jpg"), "2/3 · Post", photo = true, place = ItemPlace("Instagram:fixture", "Instagram:two", 2, 3))
            return partial.copy(extraOutputs = listOf(second) + partial.extraOutputs, incomplete = null)
        }
    }
    private class CountingPublisher : VideoPublisher {
        val published = mutableListOf<String>()
        val removed = mutableListOf<String>()
        override suspend fun publish(job: DownloadJob, video: DownloadedVideo) =
            "content://media/external/file/${published.size + 1}".also { published += it }
        override suspend fun remove(uri: String) { removed += uri }
    }
    @Test fun incompletePostKeepsItsItemsButIsNeverMarkedSaved() = runBlocking {
        val gallery = CountingPublisher()
        worker().execute(db.downloads(), incompleteEngine(PhotoPostException("Not provided")), gallery, false)
        val partial = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, partial.status)
        assertNull(partial.mediaUri)
        assertEquals("2 of 3 items were saved. Missing: item 2.", partial.error)
        assertEquals(gallery.published, partial.outputs().map { it.uri })
        assertEquals("Only these may be offered as partial files", partial.outputs(), partial.unfinishedOutputs())
        assertEquals(2, gallery.published.size)
        assertTrue(gallery.removed.isEmpty())
        assertEquals("Its files stay tracked", 0, db.downloads().removeFinished(job.id))
    }
    @Test fun incompleteResaveKeepsTheEarlierFilesAndNamesItemsByTheirPlace() = runBlocking {
        val earlier = MediaOutput("content://media/external/video/media/old", "video/mp4", "Earlier save")
        db.downloads().outputs(job.id, encodeOutputs(listOf(earlier)))
        val names = mutableListOf<String>()
        val gallery = object : VideoPublisher {
            var failAt = 0
            val removed = mutableListOf<String>()
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                names += job.id
                if (names.size == failAt) throw PhotoPostException("Not saved")
                return "content://fixture/${job.id}"
            }
            override suspend fun remove(uri: String) { removed += uri }
        }
        val partial = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(File(directory, "two.mp4"), "Post", position = 2,
                    extraOutputs = listOf(DownloadedVideo(File(directory, "four.jpg"), "4/4 · Post", photo = true, position = 4)),
                    incomplete = IncompletePost("2 of 4 items were saved.", PhotoPostException("Not provided")))
        }
        worker().execute(db.downloads(), partial, gallery, false)
        val failed = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals(listOf("${job.id}-002", "${job.id}-004"), names)
        assertEquals(listOf(earlier.uri) + names.map { "content://fixture/$it" }, failed.outputs().map { it.uri })
        assertEquals("The earlier file is not a partial one", listOf(false, true, true), failed.outputs().map { it.unfinished })
        assertTrue(gallery.removed.isEmpty())

        // A failure half-way takes back only the new file.
        db.downloads().outputs(job.id, encodeOutputs(listOf(earlier)))
        db.downloads().reset(job.id)
        gallery.failAt = names.size + 2
        worker().execute(db.downloads(), partial, gallery, false)
        assertEquals(listOf("content://fixture/${job.id}-002"), gallery.removed)
        assertEquals(listOf(earlier), db.downloads().get(job.id)!!.outputs())
    }
    @Test fun incompletePostTriesAgainBeforeItSavesOnlySomeItems() = runBlocking {
        val gallery = CountingPublisher()
        val interrupted = incompleteEngine(IOException("Connection reset"))
        repeat(2) {
            assertEquals(ListenableWorker.Result.retry(), worker().execute(db.downloads(), interrupted, gallery, false))
            assertEquals(JobStatus.RETRYING, db.downloads().get(job.id)!!.status)
            assertTrue(gallery.published.isEmpty())
        }
        worker().execute(db.downloads(), interrupted, gallery, false)
        assertEquals(JobStatus.FAILED, db.downloads().get(job.id)!!.status)
        assertEquals(2, db.downloads().get(job.id)!!.outputs().size)

        assertEquals(1, db.downloads().reset(job.id))
        worker().execute(db.downloads(), completeEngine(), gallery, false)
        assertEquals(JobStatus.SAVED, db.downloads().get(job.id)!!.status)
        assertTrue("The earlier files may have been edited", gallery.removed.isEmpty())
        assertEquals(gallery.published.take(2), db.downloads().get(job.id)!!.outputs().filter { it.kept }.map { it.uri })
        assertTrue(db.downloads().get(job.id)!!.outputs().none { it.unfinished })
    }
    @Test fun receiptFailureNeverRollsBackReusedSavedAlias() = runBlocking {
        val fixture = File.createTempFile("saved-alias-", ".mp4", context.cacheDir).apply { writeText("fixture") }
        try {
            val uri = android.net.Uri.fromFile(fixture).toString()
            val source = "Fixture:shared"
            val prior = job.copy(id = "prior", requestKey = "prior", status = JobStatus.SAVED,
                mediaUri = uri, sourceId = source, outputsJson = encodeOutputs(listOf(MediaOutput(uri, "video/mp4", "Prior"))))
            db.downloads().insert(prior)
            val failDao = object : DownloadDao by db.downloads() {
                override suspend fun savedOutputs(id: String, title: String, uri: String, outputs: String, destination: String): Int =
                    throw IOException("No space left on device")
            }
            val aliasEngine = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                    DownloadedVideo(fixture, "Alias", sourceId = source)
            }
            val aliasPublisher = object : VideoPublisher {
                override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = error("Saved output should be reused")
                override suspend fun remove(uri: String) { fail("Saved alias must never be rolled back") }
            }
            worker().execute(failDao, aliasEngine, aliasPublisher, false)
            assertEquals(JobStatus.FAILED, db.downloads().get(job.id)!!.status)
            assertTrue(db.downloads().get(job.id)!!.outputs().isEmpty())
            assertEquals(JobStatus.SAVED, db.downloads().get(prior.id)!!.status)
            assertTrue(fixture.exists())
        } finally { fixture.delete() }
    }

    @Test fun firstItemAloneReusesTheFileThatAnOlderVersionSaved() = runBlocking {
        val fixture = File.createTempFile("first-item-", ".mp4", context.cacheDir).apply { writeText("first item") }
        try {
            val source = "Instagram:ChildItem12"
            val older = MediaOutput(android.net.Uri.fromFile(fixture).toString(), "video/mp4", "First item")
            val dao = db.downloads()
            dao.insert(job.copy(id = "older", requestKey = "older", status = JobStatus.SAVED, itemIndex = 1,
                mediaUri = older.uri, sourceId = source, outputsJson = encodeOutputs(listOf(older))))
            dao.insert(job.copy(id = "picked", requestKey = "picked", itemIndex = FIRST_ITEM_ONLY))
            dao.insert(job.copy(id = "second", requestKey = "second", itemIndex = 2))
            val item = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                    DownloadedVideo(fixture, "First item", sourceId = source)
            }
            val gallery = CountingPublisher()
            suspend fun run(id: String) = TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id))
                .build().execute(dao, item, gallery, false)
            run("picked")
            assertEquals(JobStatus.SAVED, dao.get("picked")!!.status)
            assertEquals(listOf(older.uri), dao.get("picked")!!.outputs().map { it.uri })
            assertTrue(gallery.published.isEmpty())
            run("second")
            assertEquals("Another item is never the same save", 1, gallery.published.size)
        } finally { fixture.delete() }
    }

    @Test fun everyAttemptPublishesAnItemUnderTheSameName() = runBlocking {
        val dao = db.downloads()
        val names = mutableListOf<String>()
        val gallery = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                names += MediaNaming.fileName(job, video)
                return "content://fixture/${names.size}"
            }
            override suspend fun remove(uri: String) = Unit
        }
        // Startup cleanup owns the app's staging folder and does not know these jobs.
        val staging = File(context.cacheDir, "test-staging-names")
        for ((id, caption) in listOf("aaaaaa" to "A caption", "bbbbbb" to "")) {
            dao.insert(job.copy(id = id, requestKey = id, filenameTemplate = MediaNaming.TEMPLATE_CREATOR_TITLE))
            fun source(firstIsReadable: Boolean) = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                    directory.deleteRecursively()
                    check(directory.mkdirs())
                    for (number in 1..3) {
                        val readable = number != 1 || firstIsReadable
                        // The source gives a video another title than the post.
                        File(directory, "video-00$number.info.json").writeText(org.json.JSONObject()
                            .put("title", if (readable) "Video by fixture" else "Post by fixture").put("playlist_title", "Post by fixture")
                            .put("uploader", "Fixture").put("description", caption).put("playlist_id", id)
                            .put("snaptok_kind", if (readable) "video" else "unavailable").put("snaptok_count", 3).toString())
                        if (readable) File(directory, "video-00$number.mp4").writeText("video")
                    }
                    return collectCarousel(requireNotNull(readCarousel(directory)), "", "", 1_000, { _, _ -> error("No photos") }, { _, _ -> })
                }
            }
            suspend fun attempt(engine: DownloadEngine, expected: String): List<String> {
                names.clear()
                TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id)).build()
                    .execute(dao, engine, gallery, false, stagingDirectory = staging)
                assertEquals(expected, dao.get(id)!!.status)
                return names.toList()
            }
            val partial = attempt(source(firstIsReadable = false), JobStatus.FAILED)
            assertEquals("2 of 3 items were saved. Missing: item 1. Instagram did not provide this item.", dao.get(id)!!.error)
            assertEquals(1, dao.reset(id))
            val complete = attempt(source(firstIsReadable = true), JobStatus.SAVED)
            val title = caption.ifBlank { "Post by fixture" }
            assertEquals((1..3).map { "Fixture - $title-$id-00$it.mp4" }, complete)
            assertEquals(complete.drop(1), partial)
        }
    }

    @Test fun shortOrChangedSavedAlbumIsNotReusedForANewAlias() = runBlocking {
        val first = File.createTempFile("first-image", ".jpg", context.cacheDir).apply { writeText("first") }
        val second = File.createTempFile("second-image", ".jpg", context.cacheDir).apply { writeText("second") }
        try {
            val source = "TikTok:album"
            val previous = MediaOutput(android.net.Uri.fromFile(first).toString(), "image/jpeg", "Old first image")
            db.downloads().insert(job.copy(id = "previous", status = JobStatus.SAVED, mediaUri = previous.uri,
                requestKey = "previous-alias", sourceId = source, outputsJson = encodeOutputs(listOf(previous))))
            val fresh = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                    DownloadedVideo(first, "Album", sourceId = source, photo = true,
                        extraOutputs = listOf(DownloadedVideo(second, "Second", photo = true)))
            }
            val published = mutableListOf<File>()
            val target = object : VideoPublisher {
                override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                    published += video.file
                    return "content://fixture/${job.id}"
                }
            }
            worker().execute(db.downloads(), fresh, target, false)
            assertEquals(listOf(first, second), published)
            assertEquals(2, db.downloads().get(job.id)!!.outputs().size)
            assertEquals(listOf(previous), db.downloads().get("previous")!!.outputs())
        } finally { first.delete(); second.delete() }
    }
    @Test fun interruptedManualCleanupRetainsOnlyUnremovedReceipts() = runBlocking {
        val outputs = (1..3).map { MediaOutput("content://media/external/images/media/$it", "image/jpeg", "Photo $it") }
        db.downloads().outputs(job.id, encodeOutputs(outputs))
        db.downloads().failed(job.id, JobStatus.FAILED, "Cleanup needed")
        val removed = mutableListOf<String>()
        var allowCleanup = false
        val cleanupPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = error("Only cleanup expected")
            override suspend fun remove(uri: String) {
                if (uri == outputs[1].uri && !allowCleanup) throw SecurityException("Folder access revoked")
                removed += uri
            }
        }
        val storage = StorageManager(context, db.downloads(), DownloadQueue(db.downloads(), AndroidDownloadScheduler(context, db.downloads())), cleanupPublisher)
        try {
            storage.delete(db.downloads().get(job.id)!!)
            fail("Cleanup must report denied access")
        } catch (_: SecurityException) { }
        val partial = db.downloads().get(job.id)!!
        assertEquals(outputs.drop(1), partial.outputs())
        assertEquals(listOf(outputs.first().uri), removed)
        assertEquals(0, db.downloads().removeFinished(job.id))
        allowCleanup = true
        storage.delete(partial)
        assertEquals(outputs.map { it.uri }, removed)
        assertNull(db.downloads().get(job.id))
    }
    @Test fun interruptionCannotResurrectUserCancellation() = runBlocking {
        val interrupted = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                db.downloads().cancel(job.id)
                throw CancellationException("User cancelled")
            }
        }
        try { worker().execute(db.downloads(), interrupted, publisher, false); fail("Expected cancellation") } catch (_: CancellationException) { }
        assertEquals(JobStatus.CANCELLED, db.downloads().get(job.id)!!.status)
    }
    @Test fun coroutineCancellationIsNotReportedAsFailure() = runBlocking {
        try {
            worker().execute(db.downloads(), engine(CancellationException("Stopped")), publisher, false)
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
        assertEquals(JobStatus.QUEUED, db.downloads().get(job.id)!!.status)
    }

    @Test fun foregroundPromotionBlockedContinuesAndSaves() = runBlocking {
        val result = worker().execute(
            dao = db.downloads(),
            engine = engine(),
            publisher = publisher,
            foreground = true,
            promoteForeground = { throw IllegalStateException("Foreground service quota reached") },
        )
        assertEquals(ListenableWorker.Result.success(), result)
        val saved = db.downloads().get(job.id)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals("content://media/external/video/media/1", saved.mediaUri)
    }

    @Test fun permanentFailureDeletesStagingWhileTransientRetryPreservesIt() = runBlocking {
        val staging = File(context.cacheDir, "test-staging-retry/${job.id}").apply { mkdirs() }
        val partial = File(staging, "video.mp4.part").apply { writeText("partial-chunk") }
        try {
            assertEquals(
                ListenableWorker.Result.retry(),
                worker().execute(
                    db.downloads(),
                    engine(IOException("Connection reset")),
                    publisher,
                    false,
                    stagingDirectory = staging,
                ),
            )
            assertEquals(JobStatus.RETRYING, db.downloads().get(job.id)!!.status)
            assertTrue("Retry must keep .part fragments for resume", partial.exists())

            assertEquals(
                ListenableWorker.Result.success(),
                worker(1).execute(
                    db.downloads(),
                    engine(IOException("Video is private")),
                    publisher,
                    false,
                    stagingDirectory = staging,
                ),
            )
            assertEquals(JobStatus.FAILED, db.downloads().get(job.id)!!.status)
            assertFalse("Permanent failure must remove orphaned staging dir", staging.exists())
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun userCancellationDeletesStagingWhileWorkInterruptionKeepsIt() = runBlocking {
        val staging = File(context.cacheDir, "test-staging-cancel/${job.id}").apply { mkdirs() }
        val partial = File(staging, "video.mp4.part").apply { writeText("resumable") }
        try {
            try {
                worker().execute(
                    db.downloads(),
                    engine(CancellationException("Constraint lost")),
                    publisher,
                    false,
                    stagingDirectory = staging,
                )
                fail("Expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(JobStatus.QUEUED, db.downloads().get(job.id)!!.status)
            assertTrue("Work interruption must retain staging files", partial.exists())

            val userCancelEngine = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                    db.downloads().cancel(job.id)
                    throw CancellationException("User cancelled")
                }
            }
            try {
                worker().execute(
                    db.downloads(),
                    userCancelEngine,
                    publisher,
                    false,
                    stagingDirectory = staging,
                )
                fail("Expected cancellation")
            } catch (_: CancellationException) { }
            assertEquals(JobStatus.CANCELLED, db.downloads().get(job.id)!!.status)
            assertFalse("Explicit user cancellation must clean staging dir", staging.exists())
        } finally {
            staging.deleteRecursively()
        }
    }

    @Test fun targetedDaoQueriesFilterSavedSourceAndOutputs() = runBlocking {
        val dao = db.downloads()
        val uri = "content://media/external/video/media/99"
        val saved = job.copy(
            id = "saved-1",
            requestKey = "saved-1",
            status = JobStatus.SAVED,
            sourceId = "TikTok:777",
            mediaUri = uri,
            outputsJson = encodeOutputs(listOf(MediaOutput(uri, "video/mp4", "Saved"))),
        )
        val other = job.copy(
            id = "saved-2",
            requestKey = "saved-2",
            status = JobStatus.SAVED,
            sourceId = "TikTok:888",
            mediaUri = "content://media/external/video/media/100",
            outputsJson = encodeOutputs(listOf(MediaOutput("content://media/external/video/media/100", "video/mp4", "Other"))),
        )
        dao.insert(saved)
        dao.insert(other)

        assertEquals(listOf("saved-1"), dao.savedBySourceId(job.id, "TikTok:777").map { it.id })
        assertTrue(dao.savedBySourceId("saved-1", "TikTok:777").isEmpty())
        assertEquals(setOf("saved-1", "saved-2"), dao.outputRefsExcept(job.id).map { it.id }.toSet())
        assertEquals(setOf("saved-1", "saved-2"), dao.outputRefs().map { it.id }.toSet())
    }
}
