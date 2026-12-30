package app.snaptok.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.snaptok.runBounded
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadQueueTest {
    private lateinit var db: DownloadDatabase
    private lateinit var dao: DownloadDao
    private lateinit var queue: DownloadQueue
    private lateinit var scheduler: FakeScheduler
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), DownloadDatabase::class.java).build()
        dao = db.downloads()
        scheduler = FakeScheduler()
        queue = DownloadQueue(dao, scheduler)
    }
    @After fun teardown() { db.close() }
    @Test fun duplicateSharesHaveOneDurableJob() = runBlocking {
        queue.enqueue(URL)
        assertEquals("Already queued", queue.enqueue("$URL?tracking=123"))
        assertEquals(1, dao.incomplete().size)
        assertEquals(1, scheduler.jobs.distinct().size)
    }
    @Test fun schedulingFailureLeavesRecoverableRequest() = runBlocking {
        scheduler.fail = true
        try { queue.enqueue(URL); fail("Expected scheduling failure") } catch (_: IllegalStateException) { }
        val id = dao.incomplete().single().id
        scheduler.fail = false
        queue.reconcile()
        assertEquals(id, scheduler.jobs.single())
    }
    @Test fun staleNotificationActionsNeverModifyTheNewAttempt() = runBlocking {
        queue.enqueue(URL)
        val id = dao.all().single().id
        assertFalse(queue.notificationAction(id, "old", retry = false))
        assertEquals(JobStatus.QUEUED, dao.get(id)?.status)
        assertTrue(queue.notificationAction(id, "current", retry = false))
        assertEquals(listOf(id), scheduler.cancelled)
        assertFalse(queue.notificationAction(id, "current", retry = true))
        dao.reset(id)
        dao.failed(id, JobStatus.FAILED, "Retry")
        assertFalse(queue.notificationAction(id, "old", retry = true))
        assertEquals(JobStatus.FAILED, dao.get(id)?.status)
        assertTrue(queue.notificationAction(id, "current", retry = true))
        assertEquals(JobStatus.QUEUED, dao.get(id)?.status)
        assertEquals(listOf(id, id), scheduler.jobs)
    }

    @Test fun savedJobIsNotScheduledAgain() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        dao.saved(id, "Video", "content://media/1")
        assertEquals("Already saved", queue.enqueue(URL))
        assertEquals(1, scheduler.jobs.size)
    }
    @Test fun directReelKeepsItsSourceAndMatchesTheBuild25PostKey() = runBlocking {
        val reel = "https://www.instagram.com/reel/Reel_123/"
        val post = "https://www.instagram.com/p/Reel_123/"
        queue.enqueue(reel)
        val item = dao.incomplete().single()
        assertEquals(reel, item.url)
        assertEquals(downloadRequestKey(post, DownloadOptions()), item.requestKey)
        assertEquals("Already queued", queue.enqueue(post))
        assertEquals(1, dao.all().size)
    }

    @Test fun postThatAnOlderVersionSavedAsOneItemCanBeSavedWhole() = runBlocking {
        val post = "https://www.instagram.com/p/Fixture1234/"
        queue.enqueue(post)
        val old = dao.incomplete().single().id
        dao.metadata(old, "", "", "Instagram:ChildItem12")
        dao.saved(old, "First item", "content://media/1")
        val earlier = dao.get(old)

        assertEquals("Queued — you can keep scrolling", queue.enqueue(post))
        val whole = dao.incomplete().single()
        assertNotEquals(old, whole.id)
        assertEquals("The earlier entry and its file stay as they are", earlier, dao.get(old))

        assertEquals("Already queued", queue.enqueue(post))
        dao.metadata(whole.id, "", "", "Instagram:Fixture1234")
        dao.saved(whole.id, "3 items", "content://media/2")
        assertEquals("Already saved", queue.enqueue(post))
        assertEquals(whole.id, dao.findRequest(dao.requestKeyFor(post, DownloadOptions()))?.id)
    }
    @Test fun completeInstagramSavesAreStillRecognised() = runBlocking {
        val saves = listOf("Instagram:Fixture1234" to "video/mp4", "Instagram:1234567890123" to "video/mp4", "Instagram:Other" to "image/jpeg")
        saves.forEachIndexed { index, (source, type) ->
            val post = "https://www.instagram.com/p/Fixture1234${"x".repeat(index)}/"
            queue.enqueue(post)
            val id = dao.incomplete().single().id
            dao.metadata(id, "", "", source)
            dao.outputs(id, encodeOutputs(listOf(MediaOutput("content://media/$index", type, "Saved"))))
            dao.saved(id, "Saved", "content://media/$index")
            assertEquals(source, "Already saved", queue.enqueue(post))
        }
    }
    @Test fun firstItemAloneIsADifferentRequestThanTheWholePost() = runBlocking {
        val post = "https://www.instagram.com/p/Fixture1234/"
        queue.enqueue(post, DownloadOptions())
        queue.enqueue(post, DownloadOptions(itemIndex = FIRST_ITEM_ONLY))
        assertEquals(setOf(FIRST_ITEM_ONLY, 1), dao.incomplete().map { it.itemIndex }.toSet())
    }
    @Test fun firstItemAloneFindsTheOlderSaveOfThatItem() = runBlocking {
        var fileExists = true
        val queue = DownloadQueue(dao, scheduler, fileExists = { fileExists })
        val post = "https://www.instagram.com/p/Fixture1234/"
        val firstItem = DownloadOptions(itemIndex = FIRST_ITEM_ONLY)
        queue.enqueue(post)
        val old = dao.incomplete().single().id
        dao.metadata(old, "", "", "Instagram:ChildItem12")
        dao.saved(old, "First item", "content://media/1")
        val earlier = dao.get(old)

        assertEquals("Already saved", queue.enqueue(post, firstItem))
        assertTrue(dao.incomplete().isEmpty())

        // Downloading the older entry again would save the whole post, so a lost file gets a request of its own.
        fileExists = false
        assertEquals("Queued — you can keep scrolling", queue.enqueue(post, firstItem))
        assertEquals(FIRST_ITEM_ONLY, dao.incomplete().single().itemIndex)
        assertEquals(earlier, dao.get(old))
    }
    @Test fun wholeSaveDoesNotStandInForItsFirstItem() = runBlocking {
        val post = "https://www.instagram.com/p/Fixture1234/"
        queue.enqueue(post)
        val whole = dao.incomplete().single().id
        dao.metadata(whole, "", "", "Instagram:Fixture1234")
        dao.saved(whole, "3 items", "content://media/1")
        assertEquals("Queued — you can keep scrolling", queue.enqueue(post, DownloadOptions(itemIndex = FIRST_ITEM_ONLY)))
    }
    @Test fun soundOfTheFirstItemIsOneRequestHoweverItWasChosen() = runBlocking {
        val post = "https://www.instagram.com/p/Fixture1234/"
        queue.enqueue(post, DownloadOptions(audioOnly = true))
        assertEquals("Already queued", queue.enqueue(post, DownloadOptions(audioOnly = true, itemIndex = FIRST_ITEM_ONLY)))
    }
    @Test fun recoveredRequestForTheFirstItemIsFoundAgain() = runBlocking {
        val post = "https://www.instagram.com/p/Fixture1234/"
        for (audio in listOf(true, false)) {
            val options = DownloadOptions(audioOnly = audio, itemIndex = FIRST_ITEM_ONLY)
            queue.enqueue(post, options)
            val id = dao.incomplete().single { it.audioOnly == audio }.id
            dao.failed(id, JobStatus.FAILED, "Folder access revoked")
            queue.retryWithFolder(id, "content://test/tree/new", "New")
            val moved = options.copy(destinationTreeUri = "content://test/tree/new", destinationLabel = "New")
            assertEquals("Already queued", queue.enqueue(post, moved))
            if (audio) assertEquals("Already queued", queue.enqueue(post, moved.copy(itemIndex = 1)))
            assertEquals(1, dao.incomplete().count { it.audioOnly == audio })
        }
    }
    @Test fun cancelledJobCanBeSharedAgain() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        queue.cancel(id)
        assertEquals(JobStatus.CANCELLED, dao.get(id)!!.status)
        assertEquals(listOf(id), scheduler.cancelled)
        assertEquals("Queued again", queue.enqueue(URL))
        assertEquals(JobStatus.QUEUED, dao.get(id)!!.status)
        assertTrue(scheduler.replaced)
    }
    @Test fun exportCleanupCannotRetryOriginalSource() = runBlocking {
        val exported = DownloadJob("exported", URL, status = JobStatus.FAILED,
            mediaUri = "content://media/external/video/media/2", requestKey = "export:exported")
        dao.insert(exported)
        try { queue.retry(exported.id); fail("Export cleanup must not redownload the original source") }
        catch (error: IllegalArgumentException) { assertEquals("Export again from the original file.", error.message) }
        assertEquals(exported, dao.get(exported.id))
        assertTrue(scheduler.jobs.isEmpty())
        queue.enqueue(URL)
        val original = dao.incomplete().single()
        dao.failed(original.id, JobStatus.FAILED, "Retry fixture")
        queue.retry(original.id)
        assertEquals(JobStatus.QUEUED, dao.get(original.id)!!.status)
        assertEquals(listOf(original.id, original.id), scheduler.jobs)
        assertTrue(scheduler.replaced)
    }
    @Test fun cancellationCannotOverwritePublication() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        dao.start(id, 1)
        dao.saving(id)
        queue.cancel(id)
        assertEquals(JobStatus.SAVING, dao.get(id)!!.status)
        assertTrue(scheduler.cancelled.isEmpty())
    }
    @Test fun databaseSurvivesReopening() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("durability-test")
        val first = Room.databaseBuilder(context, DownloadDatabase::class.java, "durability-test").build()
        first.downloads().insert(DownloadJob("persisted", URL))
        first.close()
        val second = Room.databaseBuilder(context, DownloadDatabase::class.java, "durability-test").build()
        assertEquals(URL, second.downloads().get("persisted")!!.url)
        second.close()
        context.deleteDatabase("durability-test")
        Unit
    }
    @Test fun snapshotsPreferencesAndAllowsAnotherQualityOrFolder() = runBlocking {
        var defaults = DownloadOptions(720, "content://test/tree/one", "Folder one")
        val localQueue = DownloadQueue(dao, scheduler) { defaults }
        localQueue.enqueue(URL)
        defaults = DownloadOptions(1080, "content://test/tree/two", "Folder two")
        localQueue.enqueue(URL)
        val jobs = dao.incomplete()
        assertEquals(2, jobs.size)
        assertEquals(720, jobs[0].qualityHeight)
        assertEquals("Folder one", jobs[0].destinationLabel)
        assertEquals(1080, jobs[1].qualityHeight)
        assertEquals("Already queued", localQueue.enqueue(URL))
        assertEquals(2, dao.incomplete().size)
    }
    @Test fun historyRemovalCannotRemoveActiveJobs() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        assertEquals(0, dao.removeFinished(id))
        assertNotNull(dao.get(id))
        queue.cancel(id)
        assertEquals(1, dao.removeFinished(id))
        assertNull(dao.get(id))
    }
    @Test fun missingSavedFileCanBeQueuedAgain() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        dao.start(id, 3)
        dao.saved(id,"Previously saved","content://missing/file")
        val recovery = DownloadQueue(dao,scheduler,fileExists={false})
        assertEquals("Saved file missing — downloading again",recovery.enqueue(URL))
        assertEquals(JobStatus.QUEUED,dao.get(id)!!.status)
        assertEquals(0, dao.get(id)!!.attempts)
        assertTrue(scheduler.replaced)
    }
    @Test fun savedEntryLeftWithOnlySubtitlesCanBeQueuedAgain() = runBlocking {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        dao.saved(id, "Clip", "content://media/1")
        val subtitle = encodeOutputs(listOf(MediaOutput("content://media/2", "application/x-subrip", "Clip (SRT)")))
        dao.remainingOutputs(id, subtitle, null)
        assertFalse(queue.filesAvailable(dao.get(id)!!))
        assertEquals("Saved file missing — downloading again", queue.enqueue(URL))
        assertEquals(JobStatus.QUEUED, dao.get(id)!!.status)
        assertEquals("The subtitle stays on record", subtitle, dao.get(id)!!.outputsJson)
    }
    @Test fun capturesNetworkSizeAndMediaSelection() = runBlocking {
        queue.enqueue(URL,DownloadOptions(unmetered=true,charging=true,maxSizeMb=50,itemIndex=2,audioOnly=true))
        val job=dao.incomplete().single()
        assertTrue(job.unmetered);assertTrue(job.charging);assertTrue(job.audioOnly)
        assertEquals(50,job.maxSizeMb);assertEquals(2,job.itemIndex)
        assertTrue(job.requestKey.contains("item=2"));assertTrue(job.requestKey.endsWith("|audio"))
    }
    @Test fun newRequestAfterFailureCanChangeLimitsWithoutDuplicatingHistory() = runBlocking {
        queue.enqueue(URL,DownloadOptions(maxSizeMb=50))
        val id=dao.incomplete().single().id
        dao.failed(id,JobStatus.FAILED,"Too large")
        queue.enqueue(URL,DownloadOptions(maxSizeMb=250,charging=true))
        assertEquals(250,dao.get(id)!!.maxSizeMb);assertTrue(dao.get(id)!!.charging)
        assertEquals(1,dao.incomplete().size)
    }
    @Test fun newRequestRefreshesOutputPreferencesButRetryKeepsItsSnapshot() = runBlocking {
        val old = DownloadOptions(filenameTemplate = "creator_title", subfolderMode = "creator")
        queue.enqueue(URL, old)
        val job = dao.incomplete().single()
        dao.failed(job.id, JobStatus.FAILED, "Simulated interruption")
        queue.retry(job.id)
        assertEquals(job, dao.get(job.id))
        dao.failed(job.id, JobStatus.FAILED, "Simulated interruption")
        queue.enqueue(URL, DownloadOptions(embedMetadata = false, charging = true))
        val next = dao.incomplete().single()
        assertEquals(job.id, next.id)
        assertTrue(next.charging)
        assertFalse(next.embedMetadata)
        assertEquals("none", next.subfolderMode)
        assertEquals("id", next.filenameTemplate)
    }

    @Test fun loweredPlaylistLimitDoesNotDiscardTheLastSelections() = runBlocking {
        val selected = (1..30).map { "https://www.youtube.com/watch?v=abcdefgh" + it.toString().padStart(3, '0') }
        val result = queue.enqueuePlaylistForResult(selected, cap = 25)
        assertEquals(SaveOutcome.NEEDS_ACTION, result.outcome)
        assertTrue(result.message.contains("25"))
        assertTrue(dao.incomplete().isEmpty())
    }

    @Test fun folderRecoveryKeepsTheJobAndItsOriginalOptions() = runBlocking {
        val original = DownloadOptions(720, "content://test/tree/old", "Old folder", unmetered = true,
            charging = true, maxSizeMb = 250, itemIndex = 3, photoMode = "both", slideSeconds = 6, slideMusic = false)
        queue.enqueue(URL, original)
        val id = dao.incomplete().single().id
        dao.start(id, 2)
        dao.failed(id, JobStatus.FAILED, "Folder access was revoked.")
        val failed = dao.get(id)!!
        val newFolder = original.copy(destinationTreeUri = "content://test/tree/new", destinationLabel = "New folder")

        assertEquals("Queued again", queue.retryWithFolder(id, newFolder.destinationTreeUri, newFolder.destinationLabel))

        assertEquals(failed.copy(status = JobStatus.QUEUED, progress = 0, attempts = 0, error = null,
            destinationTreeUri = newFolder.destinationTreeUri, destinationLabel = newFolder.destinationLabel,
            requestKey = downloadRequestKey(URL, newFolder)), dao.get(id))
        assertEquals(listOf(id, id), scheduler.jobs)
        assertTrue(scheduler.replaced)
        assertEquals("Already queued", queue.enqueue(URL, newFolder))
        assertEquals(1, dao.all().size)
    }
    @Test fun sizeRecoveryOnlyChangesTheLimitOnTheSameJob() = runBlocking {
        queue.enqueue(URL, DownloadOptions(maxSizeMb = 50, itemIndex = 2, audioOnly = true, charging = true))
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "This download exceeds its file size limit.")
        val failed = dao.get(id)!!

        assertEquals("Queued again", queue.retryWithSizeLimit(id, 250))

        assertEquals(failed.copy(status = JobStatus.QUEUED, error = null, maxSizeMb = 250), dao.get(id))
        assertEquals(listOf(id, id), scheduler.jobs)
        assertEquals(1, dao.all().size)
    }

    @Test fun explicitSilentRetryKeepsTheAlbumAndOtherSettings() = runBlocking {
        val options = DownloadOptions(qualityHeight = 720, photoMode = "both", slideSeconds = 5, slideMusic = true, charging = true)
        queue.enqueue(URL, options)
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "This post has no accessible music.")
        val before = dao.get(id)!!
        queue.retryWithoutMusic(id)
        assertEquals(before.copy(status = JobStatus.QUEUED, error = null, slideMusic = false,
            requestKey = downloadRequestKey(URL, options.copy(slideMusic = false))), dao.get(id))
    }
    @Test fun recoveryLeavesConflictingAndPartialJobsUntouched() = runBlocking {
        queue.enqueue(URL, DownloadOptions(destinationTreeUri = "content://test/tree/old"))
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "Folder access was revoked.")
        queue.enqueue(URL, DownloadOptions(destinationTreeUri = "content://test/tree/existing"))
        val failed = dao.get(id)!!
        try { queue.retryWithFolder(id, "content://test/tree/existing", "Existing"); fail("Duplicate destination accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(failed, dao.get(id))
        dao.outputs(id, encodeOutputs(listOf(MediaOutput("content://test/file", "video/mp4", "Partial"))))
        val partial = dao.get(id)!!
        try { queue.retryWithSizeLimit(id, 2048); fail("Partial output was ignored") }
        catch (error: IllegalArgumentException) { assertFalse("These may be good files", error.message!!.contains("Delete")) }
        assertEquals(partial, dao.get(id))
        dao.outputs(id, encodeOutputs(listOf(MediaOutput("content://test/file", "video/mp4", "Partial", unfinished = true))))
        try { queue.retryWithSizeLimit(id, 2048); fail("Partial output was ignored") }
        catch (error: IllegalArgumentException) { assertEquals("Delete the partial files before starting another download.", error.message) }
        assertEquals(2, scheduler.jobs.size)
    }
    @Test fun openHttpsAndPlaylistItemsEnqueueAndRespectCap() = runBlocking {
        val result = queue.enqueue("https://vimeo.com/123456789")
        assertEquals("Queued — you can keep scrolling", result)
        val playlistResult = queue.enqueuePlaylist(
            listOf(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://www.youtube.com/watch?v=9bZkp7q19f0",
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            ),
            cap = 2,
        )
        assertEquals("Queued 2 playlist items", playlistResult)
        assertEquals(3, dao.incomplete().size)
    }

    @Test fun blockedCustomArgsAreRejectedBeforeEnqueue() = runBlocking {
        try {
            queue.enqueue(URL, DownloadOptions(customArgs = "--exec 'rm -rf /'"))
            fail("Unsafe custom yt-dlp flag should be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("blocked"))
        }
        assertTrue(dao.incomplete().isEmpty())
    }

    @Test fun callerCancelledBetweenTheDatabaseAndWorkManagerStillSchedules() = runBounded {
        lateinit var caller: Job
        val scheduled = mutableListOf<String>()
        val stored = dao
        val cancelling = object : DownloadDao by stored {
            override suspend fun insert(job: DownloadJob) = stored.insert(job).also { caller.cancel() }
            override suspend fun reset(id: String) = stored.reset(id).also { caller.cancel() }
            override suspend fun missing(id: String) = stored.missing(id).also { caller.cancel() }
            override suspend fun resetWithRecoveryOptions(id: String, tree: String?, label: String, limit: Int, music: Boolean, key: String) =
                stored.resetWithRecoveryOptions(id, tree, label, limit, music, key).also { caller.cancel() }
        }
        // The real scheduler switches dispatcher, which stops a cancelled caller.
        val work = object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) { currentCoroutineContext().ensureActive(); scheduled += id }
            override suspend fun cancel(id: String) = Unit
        }
        val local = DownloadQueue(cancelling, work, fileExists = { false })
        suspend fun cancelledCallerSchedules(action: suspend () -> Unit) {
            scheduled.clear()
            coroutineScope {
                caller = launch(start = CoroutineStart.LAZY) { action() }
                caller.join()
            }
            val job = stored.incomplete().single()
            assertEquals(JobStatus.QUEUED, job.status)
            assertEquals(listOf(job.id), scheduled)
        }
        cancelledCallerSchedules { local.enqueue(URL) }
        val id = stored.incomplete().single().id
        stored.failed(id, JobStatus.FAILED, "Fixture")
        cancelledCallerSchedules { local.retry(id) }
        stored.failed(id, JobStatus.FAILED, "Fixture")
        cancelledCallerSchedules { local.enqueue(URL) }
        stored.failed(id, JobStatus.FAILED, "Fixture")
        cancelledCallerSchedules { local.retryWithSizeLimit(id, 2048) }
        stored.saved(id, "Saved", "content://media/1")
        cancelledCallerSchedules { local.enqueue(URL) }
    }

    @Test fun aShareCancelledWhileItsEntryIsBeingDeletedWritesNothing() = runBounded {
        queue.enqueue(URL)
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "Fixture")
        val before = dao.get(id)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coroutineScope {
            val removal = launch { queue.removing(id) { started.complete(Unit); release.await() } }
            started.await()
            // Checking files takes no queue lock, so a delete never holds it up.
            assertTrue(queue.filesAvailable(DownloadJob(id, URL, status = JobStatus.SAVED, title = "Video", mediaUri = "content://media/1")))
            val share = launch(start = CoroutineStart.UNDISPATCHED) { queue.enqueue(URL) }
            // Another download is let through, by which time the share is waiting for the delete.
            queue.enqueue("https://www.tiktok.com/@author/video/9876543210")
            assertFalse(share.isCompleted)
            share.cancelAndJoin()
            release.complete(Unit)
            removal.join()
        }
        assertEquals(before, dao.get(id))
        assertEquals("Queued again", queue.enqueue(URL))
    }

    @Test fun requeueingAnOlderEntryKeepsItsOnlyFileRecord() = runBlocking {
        val uri = "content://media/external/video/media/7"
        dao.insert(DownloadJob("legacy", URL, status = JobStatus.SAVED, title = "Legacy", mediaUri = uri))
        assertEquals("[]", dao.get("legacy")!!.outputsJson)
        val unavailable = DownloadQueue(dao, scheduler, fileExists = { false })
        assertEquals("Saved file missing — downloading again", unavailable.enqueue(URL))
        val queued = dao.get("legacy")!!
        assertEquals(JobStatus.QUEUED, queued.status)
        assertEquals(listOf(MediaOutput(uri, "video/mp4", "Legacy")), queued.outputs())
    }

    @Test fun temporaryFileCleanupKeepsActiveJobsAndRemovesFoldersItDoesNotKnow() = runBlocking {
        queue.enqueue(URL)
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "cleanup-test")
        fun part(id: String) = File(root, "$id/attempt/video.mp4.part").apply { parentFile!!.mkdirs(); writeText("part") }
        val active = part(dao.incomplete().single().id)
        val unknown = part("unknown")
        try {
            queue.cleanTemporaryFiles(root)
            assertTrue(active.exists())
            assertFalse(unknown.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private class FakeScheduler : DownloadScheduler {
        override suspend fun isCurrent(id: String, workId: String) = workId == "current"
        val jobs = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        var fail = false
        var replaced = false
        override suspend fun schedule(id: String, replace: Boolean) {
            check(!fail)
            jobs.add(id)
            replaced = replace
        }
        override suspend fun cancel(id: String) { cancelled.add(id) }
    }
    companion object { const val URL = "https://www.tiktok.com/@author/video/1234567890" }
}
