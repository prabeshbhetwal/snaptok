package app.snaptok.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.snaptok.SnapTokApplication
import app.snaptok.download.DownloadedVideo
import app.snaptok.download.VideoPublisher
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class StorageManagerTest {
    private lateinit var db: DownloadDatabase
    private lateinit var storage: StorageManager
    private val removed = mutableListOf<String>()
    private val job = DownloadJob("delete-job", "https://www.tiktok.com/@author/photo/1234567890")
    private fun photos(vararg names: String) =
        encodeOutputs(names.map { MediaOutput("content://fixture/$it", "image/jpeg", it) })

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        storage = StorageManager(context, db.downloads(), object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String = error("Only deletion expected")
            override suspend fun remove(uri: String) { removed += uri }
        })
    }

    @After fun teardown() { db.close() }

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
