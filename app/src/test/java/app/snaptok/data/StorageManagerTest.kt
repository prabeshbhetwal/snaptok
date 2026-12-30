package app.snaptok.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.snaptok.SnapTokApplication
import app.snaptok.download.DownloadEngine
import app.snaptok.download.DownloadWorker
import app.snaptok.download.DownloadedVideo
import app.snaptok.download.VideoPublisher
import app.snaptok.runBounded
import app.snaptok.ui.DownloadRecovery
import app.snaptok.ui.DownloadRecoveryAction
import app.snaptok.ui.downloadRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
class StorageManagerTest {
    private lateinit var db: DownloadDatabase
    private lateinit var queue: DownloadQueue
    private lateinit var storage: StorageManager
    private val scheduled = mutableListOf<String>()
    private val removed = mutableListOf<String>()
    private val job = DownloadJob("delete-job", "https://www.tiktok.com/@author/photo/1234567890")
    private fun photos(vararg names: String) =
        encodeOutputs(names.map { MediaOutput("content://fixture/$it", "image/jpeg", it) })

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        queue = DownloadQueue(db.downloads(), object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) { scheduled += id }
            override suspend fun cancel(id: String) = Unit
        })
        storage = storage()
    }

    private fun storage(dao: DownloadDao = db.downloads(), beforeRemove: suspend (String) -> Unit = {}) =
        StorageManager(ApplicationProvider.getApplicationContext(), dao, queue, object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = error("Only deletion expected")
            override suspend fun remove(uri: String) {
                beforeRemove(uri)
                removed += uri
            }
        })

    @After fun teardown() { db.close() }

    @Test fun interruptedExportDeletionCanBeFinishedAfterReopening() = runBlocking {
        val dao = db.downloads()
        val uri = "content://fixture/trimmed"
        val copy = job.exportCopy("trimmed", false).copy(mediaUri = uri)
        dao.insert(copy)
        assertEquals(1, dao.beginDeletion(copy.id, encodeOutputs(copy.outputs())))
        assertEquals(1, dao.recoverDeletions("Interrupted"))
        val recovered = requireNotNull(dao.get(copy.id))
        assertEquals(JobStatus.FAILED, recovered.status)
        assertEquals(uri, recovered.unfinishedOutputs().single().uri)
        assertEquals(0, storage.deletePartial(recovered))
        assertEquals(listOf(uri), removed)
        assertNull(dao.get(copy.id))
    }

    /** Replays a new save finishing after the prompt captured the row. */
    private suspend fun saveNewFiles(outputs: String, uri: String) {
        val dao = db.downloads()
        if (dao.get(job.id)!!.status == JobStatus.SAVED) dao.missing(job.id) else dao.reset(job.id)
        assertEquals(1, dao.start(job.id, 1))
        assertEquals(1, dao.saving(job.id))
        assertEquals(1, dao.savedOutputs(job.id, "New save", uri, outputs, "Gallery"))
    }

    private suspend fun assertKept(confirmed: DownloadJob) {
        val before = db.downloads().get(job.id)
        try {
            storage.delete(confirmed)
            fail("A changed download must not be deleted")
        } catch (_: DownloadChangedException) { }
        assertEquals(emptyList<String>(), removed)
        assertEquals(before, db.downloads().get(job.id))
    }

    @Test fun failedDownloadThatBecomesSavedAfterThePromptIsKept(): Unit = runBlocking {
        for (old in listOf("[]", photos("one"))) {
            val confirmed = job.copy(status = JobStatus.FAILED, outputsJson = old)
            db.downloads().insert(confirmed)
            saveNewFiles(photos("one", "two"), "content://fixture/one")
            assertKept(confirmed)
            assertEquals(1, db.downloads().removeFinished(job.id))
        }
    }

    @Test fun resavedDownloadWithNewFilesIsKept(): Unit = runBlocking {
        val confirmed = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one"))
        db.downloads().insert(confirmed)
        saveNewFiles(photos("two"), "content://fixture/two")
        assertKept(confirmed)
    }

    @Test fun statusOnlyChangeIsKept(): Unit = runBlocking {
        val confirmed = job.copy(status = JobStatus.SAVED, outputsJson = photos("one"))
        db.downloads().insert(confirmed)
        db.downloads().failed(job.id, JobStatus.FAILED, "Interrupted")
        assertKept(confirmed)
    }

    @Test fun fileUsedByAnUnconfirmedEntryIsKept(): Unit = runBlocking {
        for (status in listOf(JobStatus.SAVED, JobStatus.FAILED)) {
            removed.clear()
            val confirmed = job.copy(status = status, outputsJson = photos("shared", "own"))
            // Not part of the request, as when a filter hides it. It names the file only by its primary address.
            val hidden = job.copy(id = "hidden", requestKey = "hidden", status = JobStatus.SAVED, mediaUri = "content://fixture/shared")
            db.downloads().insert(confirmed)
            db.downloads().insert(hidden)
            assertEquals(1, storage.delete(confirmed))
            assertEquals(listOf("content://fixture/own"), removed)
            assertNull(db.downloads().get(job.id))
            assertEquals(hidden, db.downloads().get("hidden"))
            assertEquals(1, db.downloads().removeFinished("hidden"))
        }
    }

    @Test fun confirmedAliasThatChangesBeforeTheLockKeepsItsFile(): Unit = runBlocking {
        val first = job.copy(status = JobStatus.SAVED, outputsJson = photos("shared"))
        val second = first.copy(id = "alias", requestKey = "alias")
        db.downloads().insert(first)
        db.downloads().insert(second)
        db.downloads().outputs("alias", photos("shared", "new"))
        val changed = db.downloads().get("alias")
        val outcome = storage.deleteAll(listOf(first, second))
        assertEquals(listOf(1, 1, 1, 0), listOf(outcome.deleted, outcome.changed, outcome.keptFiles, outcome.errors.size))
        assertEquals(emptyList<String>(), removed)
        assertNull(db.downloads().get(job.id))
        assertEquals(changed, db.downloads().get("alias"))
    }

    @Test fun confirmedEntriesSharingAFileDeleteItOnce(): Unit = runBlocking {
        val first = job.copy(status = JobStatus.SAVED, outputsJson = photos("shared"))
        val second = first.copy(id = "alias", requestKey = "alias", status = JobStatus.FAILED)
        db.downloads().insert(first)
        db.downloads().insert(second)
        val outcome = storage.deleteAll(listOf(first, second))
        assertEquals(listOf(2, 0, 0, 0), listOf(outcome.deleted, outcome.changed, outcome.keptFiles, outcome.errors.size))
        assertEquals(listOf("content://fixture/shared"), removed)
        assertEquals(emptyList<DownloadJob>(), db.downloads().all())
    }

    @Test fun sameFileUnderAnotherAddressIsKept(): Unit = runBlocking {
        val pairs = listOf(
            "content://media/external/images/media/7" to "content://media/external_primary/images/media/7",
            "content://documents/tree/root/document/root%2Fphoto.jpg" to "content://documents/tree/root%2Fsub/document/root%2Fphoto.jpg",
        )
        for ((address, otherAddress) in pairs) {
            val confirmed = job.copy(status = JobStatus.SAVED, mediaUri = address)
            db.downloads().insert(confirmed)
            db.downloads().insert(job.copy(id = "other", requestKey = "other", status = JobStatus.SAVED, mediaUri = otherAddress))
            assertEquals(1, storage.delete(confirmed))
            assertEquals(emptyList<String>(), removed)
            assertNull(db.downloads().get(job.id))
            assertEquals(1, db.downloads().removeFinished("other"))
        }
    }

    @Test fun keptOriginalsAreDeletedOnlyWhereNoOtherEntryUsesThem(): Unit = runBlocking {
        val failed = job.copy(status = JobStatus.FAILED, title = "Album", outputsJson = photos("shared", "survivor"),
            error = "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry.")
        val other = job.copy(id = "other", requestKey = "other", status = JobStatus.SAVED, outputsJson = photos("shared"))
        db.downloads().insert(failed)
        db.downloads().insert(other)
        assertEquals(1, storage.delete(failed))
        assertEquals(listOf("content://fixture/survivor"), removed)
        assertNull(db.downloads().get(job.id))
        assertEquals(other, db.downloads().get("other"))
    }

    private fun mixedEntry(status: String = JobStatus.FAILED) = job.copy(status = status, title = "Album", outputsJson = encodeOutputs(listOf(
        MediaOutput("content://media/external/images/media/1", "image/jpeg", "Kept one"),
        MediaOutput("content://media/external/images/media/2", "image/jpeg", "Kept two"),
        MediaOutput("content://media/external/images/media/3", "image/jpeg", "New one", unfinished = true),
        MediaOutput("content://media/external/images/media/4", "image/jpeg", "New shared", unfinished = true),
        MediaOutput("content://media/external/images/media/5", "image/jpeg", "New two", unfinished = true),
    )))

    /** Uses the mixed entry's fourth file under another volume name. */
    private val sharing = job.copy(id = "sharing", requestKey = "sharing", status = JobStatus.SAVED,
        mediaUri = "content://media/external_primary/images/media/4")

    @Test fun deletingPartialFilesKeepsOriginalsAndSharedFiles(): Unit = runBlocking {
        for (status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
            removed.clear()
            val mixed = mixedEntry(status)
            db.downloads().insert(mixed)
            db.downloads().insert(sharing)
            assertEquals(1, storage.deletePartial(mixed))
            assertEquals(listOf(3, 5).map { "content://media/external/images/media/$it" }, removed)
            val left = db.downloads().get(job.id)!!
            assertEquals(mixed.copy(outputsJson = left.outputsJson), left)
            assertEquals(mixed.outputs().take(2), left.outputs())
            assertEquals(sharing, db.downloads().get("sharing"))

            // Nothing partial is left, so the originals can only be deleted as such.
            try {
                storage.deletePartial(left)
                fail("Kept originals must not be deleted as partial files")
            } catch (_: IllegalArgumentException) { }
            assertEquals(2, removed.size)
            assertEquals(left, db.downloads().get(job.id))
            storage.delete(left)
            storage.delete(sharing)
        }
    }

    @Test fun interruptedPartialCleanupKeepsTheRemainingMarks(): Unit = runBlocking {
        val mixed = mixedEntry()
        db.downloads().insert(mixed)
        db.downloads().insert(sharing)
        var denied = true
        val interrupted = storage { if (denied && it.endsWith("/5")) throw SecurityException("Folder access revoked") }
        try {
            interrupted.deletePartial(mixed)
            fail("Cleanup must report denied access")
        } catch (_: SecurityException) { }
        val stopped = db.downloads().get(job.id)!!
        assertEquals(mixed.outputs().filterNot { it.uri.endsWith("/3") }, stopped.outputs())
        assertEquals(mixed.outputs().takeLast(2), stopped.unfinishedOutputs())

        denied = false
        assertEquals(1, interrupted.deletePartial(stopped))
        assertEquals(listOf(3, 5).map { "content://media/external/images/media/$it" }, removed)
        assertEquals(mixed.outputs().take(2), db.downloads().get(job.id)!!.outputs())
    }

    @Test fun entryWithOnlyPartialFilesIsRemovedWithThem(): Unit = runBlocking {
        val partial = mixedEntry().let { it.copy(outputsJson = encodeOutputs(it.unfinishedOutputs())) }
        db.downloads().insert(partial)
        db.downloads().insert(sharing)
        assertEquals(1, storage.deletePartial(partial))
        assertEquals(listOf(3, 5).map { "content://media/external/images/media/$it" }, removed)
        assertNull(db.downloads().get(job.id))

        // A failed export records its file only as the primary one, without a mark.
        val export = job.copy(status = JobStatus.FAILED, requestKey = "export:${job.id}", mediaUri = "content://media/external/video/media/9")
        db.downloads().insert(export)
        assertEquals(0, storage.deletePartial(export))
        assertEquals("content://media/external/video/media/9", removed.last())
        assertNull(db.downloads().get(job.id))
    }

    @Test fun partialFilesThatChangeAfterThePromptAreKept(): Unit = runBlocking {
        val mixed = mixedEntry()
        db.downloads().insert(mixed)
        // The same addresses, but the confirmed files are no longer partial.
        db.downloads().outputs(job.id, encodeOutputs(mixed.outputs().map { it.copy(unfinished = false) }))
        val before = db.downloads().get(job.id)
        try {
            storage.deletePartial(mixed)
            fail("Files that are no longer partial must not be deleted")
        } catch (_: DownloadChangedException) { }
        assertEquals(emptyList<String>(), removed)
        assertEquals(before, db.downloads().get(job.id))
    }

    @Test fun entryQueuedAgainWhileAnotherIsDeletedKeepsItsFiles() = runBounded {
        val dao = db.downloads()
        queue.enqueue(job.url)
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "Interrupted")
        dao.outputs(id, photos("shared", "later"))
        val later = dao.get(id)!!
        val first = job.copy(requestKey = "first", status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "shared"))
        dao.insert(first)
        val deleting = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = storage { if (it.endsWith("/one")) { deleting.complete(Unit); finish.await() } }
        val outcome = async { slow.deleteAll(listOf(first, later)) }
        deleting.await()
        // Deleting one entry does not hold up sharing the link of another.
        assertEquals("Queued again", queue.enqueue(job.url))
        finish.complete(Unit)

        val result = outcome.await()
        assertEquals(listOf(1, 1, 1, 0), listOf(result.deleted, result.changed, result.keptFiles, result.errors.size))
        assertEquals(listOf("content://fixture/one"), removed)
        assertNull(dao.get(first.id))
        assertEquals(later.copy(status = JobStatus.QUEUED, error = null), dao.get(id))
        assertEquals(listOf(id, id), scheduled)
    }

    @Test fun sharingTheLinkOfAnEntryBeingDeletedStartsAfresh() = runBounded {
        val dao = db.downloads()
        queue.enqueue(job.url)
        val id = dao.incomplete().single().id
        dao.failed(id, JobStatus.FAILED, "Interrupted")
        dao.outputs(id, photos("one", "two"))
        val failed = dao.get(id)!!
        val deleting = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = storage { if (it.endsWith("/two")) { deleting.complete(Unit); finish.await() } }
        val deletion = async { slow.delete(failed) }
        deleting.await()
        val retry = async { queue.retry(id) }
        val shared = async { queue.enqueue(job.url) }
        assertEquals("Queued — you can keep scrolling", queue.enqueue("https://www.tiktok.com/@author/video/9876543210"))
        assertFalse(retry.isCompleted || shared.isCompleted)
        assertEquals(JobStatus.FAILED, dao.get(id)!!.status)
        finish.complete(Unit)

        assertEquals(0, deletion.await())
        retry.await()
        assertEquals("Queued — you can keep scrolling", shared.await())
        assertEquals(listOf("content://fixture/one", "content://fixture/two"), removed)
        assertNull(dao.get(id))
        val fresh = dao.incomplete().single { it.requestKey == failed.requestKey }
        assertEquals("[]", fresh.outputsJson)
    }

    @Test fun entryThatCannotBeRemovedIsNotReportedAsDeleted(): Unit = runBlocking {
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one"))
        db.downloads().insert(saved)
        val stuck = storage(object : DownloadDao by db.downloads() {
            override suspend fun removeFinished(id: String): Int = 0
        })
        val outcome = stuck.deleteAll(listOf(saved))
        assertEquals(listOf(0, 0, 1), listOf(outcome.deleted, outcome.changed, outcome.errors.size))
        assertTrue(outcome.errors.single() is EntryStillListedException)
        assertTrue(db.downloads().get(job.id)!!.outputs().isEmpty())
    }

    @Test fun interruptedFullDeleteLeavesOnlySurvivingFilesOnTheEntry(): Unit = runBlocking {
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "two", "three"))
        db.downloads().insert(saved)
        var denied = true
        val interrupted = storage { if (denied && it.endsWith("/two")) throw SecurityException("Folder access revoked") }
        try {
            interrupted.delete(saved)
            fail("Deletion must report denied access")
        } catch (_: SecurityException) { }
        val left = db.downloads().get(job.id)!!
        assertEquals(
            saved.copy(
                status = JobStatus.FAILED,
                mediaUri = null,
                outputsJson = photos("two", "three"),
                error = INTERRUPTED_DELETE_ADVICE,
            ),
            left,
        )
        assertEquals("Remaining files must block history-only removal", 0, db.downloads().removeFinished(job.id))
        assertTrue(left.unfinishedOutputs().isEmpty())
        assertEquals(DownloadRecovery(DownloadRecoveryAction.RETRY, INTERRUPTED_DELETE_ADVICE), downloadRecovery(left, hasPublishedOutputs = true))

        denied = false
        interrupted.delete(left)
        assertEquals(listOf("one", "two", "three").map { "content://fixture/$it" }, removed)
        assertNull(db.downloads().get(job.id))
    }

    @Test fun subtitleLeftByAnInterruptedDeleteNeverBecomesTheFileToPlay(): Unit = runBlocking {
        val video = MediaOutput("content://fixture/video", "video/mp4", "Clip")
        val subtitle = MediaOutput("content://fixture/subtitle", "application/x-subrip", "Clip (SRT)")
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = video.uri, outputsJson = encodeOutputs(listOf(video, subtitle)))
        db.downloads().insert(saved)
        var denied = true
        val interrupted = storage { if (denied && it == subtitle.uri) throw SecurityException("Folder access revoked") }
        try {
            interrupted.delete(saved)
            fail("Deletion must report denied access")
        } catch (_: SecurityException) { }
        val left = db.downloads().get(job.id)!!
        assertEquals(
            saved.copy(
                status = JobStatus.FAILED,
                mediaUri = null,
                outputsJson = encodeOutputs(listOf(subtitle)),
                error = INTERRUPTED_DELETE_ADVICE,
            ),
            left,
        )
        assertEquals("The entry still lists what is left", listOf(subtitle), left.outputs())
        assertEquals(0, db.downloads().removeFinished(job.id))

        denied = false
        assertEquals(0, interrupted.delete(left))
        assertEquals(listOf(video.uri, subtitle.uri), removed)
        assertNull(db.downloads().get(job.id))
    }

    /** Regression for PRO-215 probe 185: interrupted multi-file delete transitions out of Saved and stays repairable. */
    @Test fun interruptedMultiFileDeleteIsNoLongerSavedAndCanBeRepairedByWorker(): Unit = runBlocking {
        val post = "https://www.tiktok.com/@sample/photo/1234567890"
        val outputs = (1..3).map {
            MediaOutput("content://review/$it", "image/jpeg", "$it/3", place = ItemPlace("TikTok:1234567890", "", it, 3))
        }
        val present = outputs.map { it.uri }.toMutableSet()
        val dao = db.downloads()
        val localQueue = DownloadQueue(dao, object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) { scheduled += id }
            override suspend fun cancel(id: String) = Unit
        }, fileExists = { it in present })
        localQueue.enqueue(post)
        val id = dao.incomplete().single().id
        dao.start(id, 1)
        dao.saving(id)
        dao.savedOutputs(id, "3 photos", outputs.first().uri, encodeOutputs(outputs), "Images")

        val localStorage = StorageManager(ApplicationProvider.getApplicationContext(), dao, localQueue, object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = error("Not expected")
            override suspend fun remove(uri: String) {
                if (uri == outputs[1].uri) throw IOException("Folder no longer available")
                check(present.remove(uri))
            }
        })
        val result = localStorage.deleteAll(listOf(dao.get(id)!!))
        assertEquals(1, result.errors.size)

        val remaining = dao.get(id)!!
        assertEquals(outputs.drop(1), remaining.outputs())
        assertEquals(JobStatus.FAILED, remaining.status)
        assertNull(remaining.mediaUri)
        assertEquals(INTERRUPTED_DELETE_ADVICE, remaining.error)
        assertTrue(remaining.unfinishedOutputs().isEmpty())
        assertEquals(0, dao.removeFinished(id))
        assertEquals(DownloadRecovery(DownloadRecoveryAction.RETRY, INTERRUPTED_DELETE_ADVICE), downloadRecovery(remaining, hasPublishedOutputs = true))
        try {
            localQueue.retryWithFolder(id, "content://test/tree/other", "Other")
            fail("Option-mutating recovery must refuse while surviving files remain")
        } catch (_: IllegalArgumentException) { }

        // Re-sharing the link repairs the entry instead of claiming "Already saved".
        assertEquals("Queued again", localQueue.enqueue(post))
        assertEquals(listOf(id), dao.incomplete().map { it.id })

        // Worker repair completes and preserves surviving originals rather than deleting them.
        val repairEngine = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(
                    File(directory, "1.jpg"), "1/3", photo = true, place = ItemPlace("TikTok:1234567890", "", 1, 3),
                    extraOutputs = (2..3).map {
                        DownloadedVideo(File(directory, "$it.jpg"), "$it/3", photo = true, place = ItemPlace("TikTok:1234567890", "", it, 3))
                    },
                )
        }
        val repairRemoved = mutableListOf<String>()
        val repairPublisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = "content://review/repaired-${job.id}"
            override suspend fun remove(uri: String) { repairRemoved += uri }
            override suspend fun isMissing(uri: String) = uri !in present
        }
        TestListenableWorkerBuilder<DownloadWorker>(ApplicationProvider.getApplicationContext(), inputData = workDataOf("jobId" to id))
            .build().execute(dao, repairEngine, repairPublisher, false, attempts = localQueue.attempts)
        val repaired = dao.get(id)!!
        assertEquals(JobStatus.SAVED, repaired.status)
        assertTrue("Surviving originals must not be deleted during repair", repairRemoved.isEmpty())
        assertTrue(repaired.outputs().map { it.uri }.containsAll(outputs.drop(1).map { it.uri }))
    }

    @Test fun restartWhileDeletingDoesNotMakeTheRemainingItemsACompleteAlbum() = runBlocking {
        val dao = db.downloads()
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "two"))
        dao.insert(saved)
        assertEquals(1, dao.beginDeletion(job.id, saved.outputsJson))
        dao.remainingOutputs(job.id, photos("two"), null)
        assertEquals(0, dao.start(job.id, 1))
        assertEquals(1, dao.recoverDeletions("Interrupted"))
        val left = dao.get(job.id)!!
        assertEquals(JobStatus.FAILED, left.status)
        assertEquals(photos("two"), left.outputsJson)
        assertNull(left.mediaUri)
        assertEquals(0, dao.removeFinished(job.id))
    }

    @Test fun deleteFailingBeforeAnyFileIsRemovedKeepsEntrySaved(): Unit = runBlocking {
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "two"))
        db.downloads().insert(saved)
        val blocked = storage { throw SecurityException("Folder access revoked") }
        try {
            blocked.delete(saved)
            fail("Expected failure")
        } catch (_: SecurityException) { }
        assertEquals(saved, db.downloads().get(job.id))
        assertTrue(removed.isEmpty())
    }

    @Test fun interruptedDeletePreservesSharedFilesForOtherEntries(): Unit = runBlocking {
        val entry = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/own1", outputsJson = photos("own1", "shared", "own2"))
        val other = job.copy(id = "other", requestKey = "other", status = JobStatus.SAVED, mediaUri = "content://fixture/shared", outputsJson = photos("shared"))
        db.downloads().insert(entry)
        db.downloads().insert(other)
        var blockSecond = true
        val interrupted = storage { if (blockSecond && it.endsWith("/own2")) throw IOException("Folder unavailable") }
        val outcome = interrupted.deleteAll(listOf(entry, other))
        assertEquals(listOf(1, 0, 1, 1), listOf(outcome.deleted, outcome.changed, outcome.keptFiles, outcome.errors.size))
        assertEquals(listOf("content://fixture/own1"), removed)
        assertNull(db.downloads().get("other"))
        val left = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, left.status)
        assertNull(left.mediaUri)
        assertEquals(photos("shared", "own2"), left.outputsJson)
        assertEquals(INTERRUPTED_DELETE_ADVICE, left.error)

        blockSecond = false
        assertEquals(0, interrupted.delete(left))
        assertEquals(listOf("content://fixture/own1", "content://fixture/shared", "content://fixture/own2"), removed)
        assertNull(db.downloads().get(job.id))
    }

    @Test fun cancellationMidDeleteStillMarksRemainingEntryFailed(): Unit = runBlocking {
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "two"))
        db.downloads().insert(saved)
        val cancelling = storage { if (it.endsWith("/two")) throw CancellationException("Stopped") }
        try {
            cancelling.delete(saved)
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        val left = db.downloads().get(job.id)!!
        assertEquals(JobStatus.FAILED, left.status)
        assertNull(left.mediaUri)
        assertEquals(photos("two"), left.outputsJson)
        assertEquals(INTERRUPTED_DELETE_ADVICE, left.error)
    }

    @Test fun unchangedDownloadsAreDeletedWithTheirFiles(): Unit = runBlocking {
        val saved = job.copy(status = JobStatus.SAVED, mediaUri = "content://fixture/one", outputsJson = photos("one", "two"))
        db.downloads().insert(saved)
        // Unrelated edits do not change what would be deleted.
        db.downloads().favourite(job.id, true)
        storage.delete(saved)
        assertEquals(listOf("content://fixture/one", "content://fixture/two"), removed)
        assertNull(db.downloads().get(job.id))

        val empty = job.copy(status = JobStatus.FAILED)
        db.downloads().insert(empty)
        storage.delete(empty)
        assertNull(db.downloads().get(job.id))
    }
}
