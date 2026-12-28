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
