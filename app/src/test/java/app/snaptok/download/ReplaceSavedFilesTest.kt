package app.snaptok.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.snaptok.SnapTokApplication
import app.snaptok.data.*
import app.snaptok.runBounded
import app.snaptok.ui.AlbumMedia
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Saving again over files from an earlier save, with failures injected at each step. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SnapTokApplication::class)
class ReplaceSavedFilesTest {
    private lateinit var db: DownloadDatabase
    private lateinit var context: Context
    private val dao get() = db.downloads()
    private val old = (1..2).map { MediaOutput("content://media/external_primary/images/media/$it", "image/jpeg", label(it, 3), place = ItemPlace(POST, "", it, 3)) }
    private val gallery = Gallery()

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        old.forEach { gallery.files[it.uri] = "SnapTok-$ID-00${it.uri.last()}" }
    }
    @After fun teardown() { db.close() }

    /** Refuses a name that is taken, as the gallery and folder publishers do for different content. */
    private inner class Gallery : VideoPublisher {
        val files = linkedMapOf<String, String>()
        val removed = mutableListOf<String>()
        var beforePublish: suspend (Int) -> Unit = {}
        var beforeRemove: suspend (String) -> Unit = {}
        /** Names that already hold identical content, as the publishers detect by comparing bytes. */
        val identical = mutableMapOf<String, String>()
        private var published = 0
        override suspend fun publishFile(job: DownloadJob, video: DownloadedVideo): PublishedFile =
            identical["SnapTok-${job.id}"]?.let { PublishedFile(it, created = false) } ?: super.publishFile(job, video)
        override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
            val name = "SnapTok-${job.id}"
            if (name in files.values) throw DestinationConflictException("A conflicting file already exists")
            beforePublish(++published)
            return "content://media/external_primary/images/media/${100 + published}".also { files[it] = name }
        }
        override suspend fun remove(uri: String) {
            beforeRemove(uri)
            files.remove(uri)
            removed += uri
        }
        override suspend fun isMissing(uri: String) = uri !in files
    }

    private val album = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
            DownloadedVideo(File(directory, "1.jpg"), "Album", photo = true, place = ItemPlace(POST, "", 1, 3), extraOutputs = (2..3).map {
                DownloadedVideo(File(directory, "$it.jpg"), "Photo $it", photo = true, place = ItemPlace(POST, "", it, 3))
            })
    }

    /** A post with these items. [ids] says whether the source gives each item an id. */
    private fun post(items: String, id: String = POST, ids: Boolean = true, type: String = "jpg") = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
            val outputs = items.mapIndexed { index, item ->
                DownloadedVideo(File(directory, "$item.$type"), label(index + 1, items.length), sourceId = id, photo = type == "jpg",
                    place = ItemPlace(id, if (ids) "Fixture:$item" else "", index + 1, items.length))
            }
            return outputs.first().copy(extraOutputs = outputs.drop(1))
        }
    }
    private suspend fun saveAgain(engine: DownloadEngine): DownloadJob {
        if (dao.get(ID) == null) dao.insert(DownloadJob(ID, URL)) else assertEquals(1, dao.missing(ID))
        save(engine = engine)
        return dao.get(ID)!!.also { job ->
            assertEquals(JobStatus.SAVED, job.status)
            assertEquals("Every file on disk is on record and the other way round", gallery.files.keys, job.outputs().map { it.uri }.toSet())
            assertEquals(job.outputs().first().uri, job.mediaUri)
            assertTrue(job.outputs().none { it.unfinished })
            assertFalse("The new items come first", job.outputs().dropWhile { !it.kept }.any { !it.kept })
        }
    }
    private fun DownloadJob.kept() = outputs().filter { it.kept }.map { it.uri }

    @Test fun savingTheSamePostAgainReplacesEveryOldCopy() = runBounded {
        gallery.files.clear()
        for (ids in listOf(true, false)) {
            val first = saveAgain(post("abc", ids = ids)).outputs().map { it.uri }
            val again = saveAgain(post("abc", ids = ids))
            assertEquals(3, again.outputs().size)
            assertTrue(again.kept().isEmpty())
            assertTrue(gallery.removed.containsAll(first))
            val longer = saveAgain(post("abcd", ids = ids))
            assertEquals("A longer post still has the earlier items", 4, longer.outputs().size)
            assertEquals(1, dao.missing(ID))
            dao.outputs(ID, "[]")
            gallery.files.clear()
            assertEquals(1, dao.cancel(ID))
            assertEquals(1, dao.removeFinished(ID))
        }
    }

    @Test fun itemRemovedAtTheSourceKeepsItsOldCopyOnceHoweverOftenThePostIsSaved() = runBounded {
        gallery.files.clear()
        val (a, b, c) = saveAgain(post("abc")).outputs().map { it.uri }
        val shorter = saveAgain(post("ac"))
        assertEquals(3, shorter.outputs().size)
        assertEquals(listOf(b), shorter.kept())
        assertEquals("The old copies of the other items are replaced", listOf(a, c), gallery.removed)
        assertEquals("The album shows it", shorter.outputs(), AlbumMedia(shorter.outputs()).pages)

        repeat(2) {
            val again = saveAgain(post("ac"))
            assertEquals(3, again.outputs().size)
            assertEquals(listOf(b), again.kept())
        }

        // A failed attempt neither loses it nor offers it as a partial file.
        val recorded = dao.get(ID)!!.outputs()
        gallery.beforePublish = { throw IOException("No space left on device") }
        assertEquals(1, dao.missing(ID))
        save(engine = post("ac"))
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals(recorded, failed.outputs())
        assertTrue(failed.unfinishedOutputs().isEmpty())
        gallery.beforePublish = {}
        assertEquals(1, dao.reset(ID))
        save(engine = post("abc"))
        val restored = dao.get(ID)!!
        assertEquals(3, restored.outputs().size)
        assertTrue("The item is back, so its old copy is replaced", restored.kept().isEmpty())
        assertFalse(b in gallery.files)
    }

    @Test fun shorterPostWithoutItemIdsReplacesNothing() = runBounded {
        gallery.files.clear()
        val first = saveAgain(post("abc", ids = false)).outputs().map { it.uri }
        repeat(3) {
            val shorter = saveAgain(post("ac", ids = false))
            assertEquals("Positions no longer tell which item is gone", first, shorter.kept())
            assertEquals(5, shorter.outputs().size)
        }
        val longer = saveAgain(post("xyz", ids = false))
        assertEquals("A kept file is not replaced by position later", first, longer.kept())
        assertEquals(6, longer.outputs().size)
    }

    @Test fun anotherPostOrKindOrAnUnknownPlaceReplacesNothing() = runBounded {
        gallery.files.clear()
        val photo = saveAgain(post("a")).outputs().single().uri
        val video = saveAgain(post("a", type = "mp4"))
        assertEquals("A video does not replace a photo", listOf(photo), video.kept())
        val other = saveAgain(post("b", id = "Fixture:other", type = "mp4"))
        assertEquals("The link now leads to another video", setOf(photo, video.outputs().first().uri), other.kept().toSet())
        val unknown = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(File(directory, "b.mp4"), "Video", sourceId = "Fixture:other")
        }
        assertEquals(4, saveAgain(unknown).outputs().size)
    }

    @Test fun filesOfAnOlderVersionBelongToThePostOnRecordEvenAfterAFailedAttempt() = runBounded {
        dao.insert(DownloadJob(ID, URL, status = JobStatus.FAILED, sourceId = "TikTok:987654321", outputsJson = encodeOutputs(old.map { it.copy(place = null) })))
        assertEquals(1, dao.reset(ID))
        gallery.beforePublish = { throw IOException("No space left on device") }
        save(engine = post("xyz", ids = false))
        assertEquals(POST, dao.get(ID)!!.sourceId)
        assertEquals(old.map { it.uri }, dao.get(ID)!!.outputs().map { it.uri })
        gallery.beforePublish = {}
        assertEquals(1, dao.reset(ID))
        save(engine = post("xyz", ids = false))
        assertEquals(old.map { it.uri }, dao.get(ID)!!.kept())
        assertTrue(gallery.removed.isEmpty())
    }

    /** 2.1.0 recorded no ids. The post still has three items, but the first was removed and another was added. */
    @Test fun albumOfAnOlderVersionIsNotReplacedByPositionInAPostThatCanChange() = runBounded {
        val copies = old + MediaOutput("content://media/external_primary/images/media/3", "image/jpeg", label(3, 3))
        gallery.files[copies[2].uri] = "SnapTok-$ID-003"
        val slideshow = MediaOutput("content://media/external_primary/video/media/4", "video/mp4", "3 photos · Slideshow · Old")
        gallery.files[slideshow.uri] = "SnapTok-$ID"
        val recorded = (listOf(slideshow, copies[0].copy(label = "1/3 · Old")) + copies.drop(1)).map { it.copy(place = null) }
        dao.insert(DownloadJob(ID, "https://www.instagram.com/p/Fixture/", status = JobStatus.SAVED, sourceId = "Instagram:380938676958",
            mediaUri = slideshow.uri, outputsJson = encodeOutputs(recorded)))
        val saved = saveAgain(post("bcd", id = "Instagram:380938676958"))
        assertEquals("The only copy of the removed item is among them", recorded.map { it.uri }, saved.kept())
        assertTrue(gallery.removed.isEmpty())

        // From now on the ids are on record, so the copies do not multiply.
        val again = saveAgain(post("bcd", id = "Instagram:380938676958"))
        assertEquals(recorded.map { it.uri }, again.kept())
        assertEquals(7, again.outputs().size)
    }

    @Test fun albumOfAnOlderVersionIsReplacedByPositionInAPostThatCannotChange() = runBounded {
        dao.insert(DownloadJob(ID, URL, status = JobStatus.SAVED, sourceId = POST, mediaUri = old[0].uri,
            outputsJson = encodeOutputs(old.map { it.copy(place = null) })))
        val saved = saveAgain(post("abc", ids = false))
        assertEquals(3, saved.outputs().size)
        assertEquals(old.map { it.uri }, gallery.removed)
    }

    @Test fun oldFileThatIsGoneIsNotKeptOnRecord() = runBounded {
        gallery.files.clear()
        val (_, b, _) = saveAgain(post("abc")).outputs().map { it.uri }
        gallery.files.remove(b)
        val shorter = saveAgain(post("ac"))
        assertEquals(2, shorter.outputs().size)
        assertTrue(shorter.kept().isEmpty())
    }

    /** A Saved album of three whose third file has gone missing. */
    private suspend fun savedAlbumWithAMissingFile(): List<MediaOutput> {
        val recorded = old + MediaOutput("content://media/external_primary/images/media/3", "image/jpeg", label(3, 3),
            place = ItemPlace(POST, "", 3, 3))
        dao.insert(DownloadJob(ID, URL, status = JobStatus.SAVED, mediaUri = old[0].uri, outputsJson = encodeOutputs(recorded)))
        assertEquals(1, dao.missing(ID))
        return recorded
    }
    private suspend fun endedWithFiles(status: String) {
        dao.insert(DownloadJob(ID, URL, status = status, outputsJson = encodeOutputs(old)))
        assertEquals(1, dao.reset(ID))
    }
    private suspend fun save(using: DownloadDao = dao, id: String = ID, engine: DownloadEngine = album) =
        TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id)).build()
            .execute(using, engine, gallery, false)
    private suspend fun assertOldFilesKept(recorded: List<MediaOutput>) {
        val job = dao.get(ID)!!
        assertNotEquals(JobStatus.SAVED, job.status)
        assertEquals(recorded, job.outputs())
        assertEquals("Only the earlier files remain", old.map { it.uri }, gallery.files.keys.toList())
        assertTrue(old.none { it.uri in gallery.removed })
    }

    @Test fun existingFilesAreRemovedOnlyOnceTheReplacementsAreSaved() = runBounded {
        savedAlbumWithAMissingFile()
        gallery.beforePublish = { assertTrue(gallery.files.keys.containsAll(old.map { it.uri })) }
        gallery.beforeRemove = {
            val job = dao.get(ID)!!
            assertEquals(JobStatus.SAVED, job.status)
            assertTrue(gallery.files.keys.containsAll(job.outputs().map { it.uri }))
        }
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(3, saved.outputs().size)
        assertEquals(saved.outputs().map { it.uri }, gallery.files.keys.toList())
        assertEquals(saved.outputs().first().uri, saved.mediaUri)
    }

    @Test fun failureAtAnyPublicationKeepsExistingFilesAndRecords() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        for (failing in 1..3) {
            var seen = 0
            gallery.beforePublish = { if (++seen == failing) throw IOException("No space left on device") }
            save()
            assertEquals(JobStatus.FAILED, dao.get(ID)!!.status)
            assertOldFilesKept(recorded)
            assertEquals(1, dao.reset(ID))
        }
    }

    @Test fun incompletePostKeepsTheEarlierSaveUntilACompleteOneReplacesIt() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        val partial = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(File(directory, "1.jpg"), "Album", photo = true, position = 1, place = ItemPlace(POST, "", 1, 3),
                    extraOutputs = listOf(DownloadedVideo(File(directory, "3.jpg"), "Photo 3", photo = true, position = 3,
                        place = ItemPlace(POST, "", 3, 3))),
                    incomplete = IncompletePost("2 of 3 items were saved.", PhotoPostException("Not provided")))
        }
        save(engine = partial)
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals("2 of 3 items were saved.", failed.error)
        assertEquals(recorded, failed.outputs().take(3))
        assertEquals(listOf("SnapTok-$ID-r1-001", "SnapTok-$ID-003"), failed.unfinishedOutputs().map { gallery.files[it.uri] })
        assertTrue(gallery.removed.isEmpty())

        // A failed publication costs neither a file nor its mark.
        var seen = 0
        gallery.beforePublish = { if (++seen == 2) throw IOException("No space left on device") }
        assertEquals(1, dao.reset(ID))
        save(engine = partial)
        assertEquals(JobStatus.FAILED, dao.get(ID)!!.status)
        assertEquals(failed.outputs(), dao.get(ID)!!.outputs())
        assertTrue(gallery.files.keys.containsAll(old.map { it.uri } + failed.unfinishedOutputs().map { it.uri }))

        gallery.beforePublish = {}
        gallery.beforeRemove = { assertEquals(JobStatus.SAVED, dao.get(ID)!!.status) }
        assertEquals(1, dao.reset(ID))
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(3, saved.outputs().size)
        assertTrue(saved.outputs().none { it.unfinished })
        assertEquals(saved.outputs().map { it.uri }.toSet(), gallery.files.keys)
    }

    @Test fun plainRetryThatFailsToPublishKeepsFilesFromAFailedOrCancelledSave() = runBounded {
        for (status in listOf(JobStatus.FAILED, JobStatus.CANCELLED)) {
            endedWithFiles(status)
            var seen = 0
            gallery.beforePublish = { if (++seen == 2) throw IOException("No space left on device") }
            save()
            assertEquals(JobStatus.FAILED, dao.get(ID)!!.status)
            assertOldFilesKept(old)
            dao.outputs(ID, "[]")
            assertEquals(1, dao.removeFinished(ID))
        }
    }

    @Test fun failureToRecordTheReplacementsKeepsExistingFilesAndRecords() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        save(object : DownloadDao by dao {
            override suspend fun savedOutputs(id: String, title: String, uri: String, outputs: String, destination: String): Int =
                throw IOException("No space left on device")
        })
        assertOldFilesKept(recorded)
    }

    @Test fun cancellationBetweenPublishingAndRemovalFinishesTheReplacement() = runBounded {
        savedAlbumWithAMissingFile()
        lateinit var execution: Job
        val cancelling = object : DownloadDao by dao {
            override suspend fun savedOutputs(id: String, title: String, uri: String, outputs: String, destination: String): Int {
                execution.cancel()
                assertTrue(gallery.removed.isEmpty())
                return dao.savedOutputs(id, title, uri, outputs, destination)
            }
        }
        execution = launch(start = CoroutineStart.LAZY) { save(cancelling) }
        execution.join()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(saved.outputs().map { it.uri }, gallery.files.keys.toList())
    }

    @Test fun cancellationWhilePublishingFailsKeepsExistingFilesAndRecords() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        lateinit var execution: Job
        gallery.beforePublish = { if (it == 2) { execution.cancel(); throw IOException("No space left on device") } }
        execution = launch(start = CoroutineStart.LAZY) { save() }
        execution.join()
        assertTrue(execution.isCancelled)
        assertOldFilesKept(recorded)
    }

    /** An Error skips the worker's rollback, leaving the state that process death would. */
    @Test fun processDeathDuringPublicationLeavesEveryFileOnRecordAndTheRerunCompletes() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        gallery.beforePublish = { if (it == 3) throw AssertionError("Process died") }
        try { save(); fail("Expected the simulated process death") }
        catch (error: AssertionError) { assertEquals("Process died", error.message) }
        val interrupted = dao.get(ID)!!
        assertEquals(JobStatus.SAVING, interrupted.status)
        assertEquals(recorded, interrupted.outputs().take(3))
        assertTrue(interrupted.outputs().map { it.uri }.containsAll(gallery.files.keys))
        assertTrue(gallery.removed.isEmpty())

        gallery.beforePublish = {}
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(3, saved.outputs().size)
        assertEquals(saved.outputs().map { it.uri }.toSet(), gallery.files.keys)
    }

    @Test fun deniedRemovalOfAnOldFileDoesNotUndoTheSavedReplacements() = runBounded {
        savedAlbumWithAMissingFile()
        gallery.beforeRemove = { if (it == old[0].uri) throw SecurityException("Folder access revoked") }
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertTrue(gallery.files.keys.containsAll(saved.outputs().map { it.uri }))
        assertFalse(old[1].uri in gallery.files)
    }

    @Test fun deniedRollbackKeepsEarlierFilesAndDoesNotSuggestDeletingThem() = runBounded {
        endedWithFiles(JobStatus.FAILED)
        gallery.beforePublish = { if (it == 2) throw IOException("No space left on device") }
        gallery.beforeRemove = { throw SecurityException("Folder access revoked") }
        save()
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals(gallery.files.keys.toList(), failed.outputs().map { it.uri })
        assertTrue(failed.error!!.contains("Your earlier files were kept."))
        assertFalse(failed.error!!.contains("Delete partial files"))
        assertEquals("Only the new file is a partial one", gallery.files.keys - old.map { it.uri }.toSet(),
            failed.unfinishedOutputs().map { it.uri }.toSet())
        assertEquals(old, failed.outputs().filterNot { it.unfinished })

        // The distinction survives further failures and ends once the job is Saved.
        gallery.beforePublish = { throw IOException("No space left on device") }
        assertEquals(1, dao.reset(ID))
        save()
        assertEquals(failed.outputs(), dao.get(ID)!!.outputs())
        gallery.beforePublish = {}
        gallery.beforeRemove = {}
        assertEquals(1, dao.reset(ID))
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertTrue(saved.outputs().none { it.unfinished })
        assertEquals(saved.outputs().map { it.uri }.toSet(), gallery.files.keys)
    }

    @Test fun survivorsOfAFailedRepairAreNotRecordedAsPartialFiles() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        dao.insert(DownloadJob("other", URL, status = JobStatus.SAVED, mediaUri = old[0].uri,
            outputsJson = encodeOutputs(recorded), requestKey = "other"))
        gallery.beforePublish = { if (it == 2) throw IOException("No space left on device") }
        save()
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertOldFilesKept(recorded)
        assertTrue(failed.unfinishedOutputs().isEmpty())
        assertFalse(failed.error!!.contains("Delete partial files"))
    }

    @Test fun unchangedFilesAreReusedEvenWhenRecordedUnderAnotherVolumeName() = runBounded {
        val legacy = old[0].copy(uri = "content://media/external/images/media/1")
        dao.insert(DownloadJob(ID, URL, status = JobStatus.FAILED, outputsJson = encodeOutputs(listOf(legacy))))
        dao.reset(ID)
        val reusing = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo) = old[0].uri
            override suspend fun remove(uri: String) = fail("The reused file must not be removed: $uri")
        }
        val single = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(File(directory, "1.jpg"), "Photo", photo = true)
        }
        TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to ID)).build()
            .execute(dao, single, reusing, false)
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertEquals(listOf(old[0].uri), dao.get(ID)!!.outputs().map { it.uri })
    }

    @Test fun filesSharedByTwoQueuedRepairsSurviveTheFirstSaveAndTheSecondFailure() = runBounded {
        val recorded = savedAlbumWithAMissingFile()
        dao.insert(DownloadJob("other", URL, status = JobStatus.SAVED, mediaUri = old[0].uri,
            outputsJson = encodeOutputs(recorded), requestKey = "other"))
        assertEquals(1, dao.missing("other"))

        save()
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertTrue("The other repair still needs the originals", gallery.files.keys.containsAll(old.map { it.uri }))

        var seen = 0
        gallery.beforePublish = { if (++seen == 2) throw IOException("No space left on device") }
        save(id = "other")
        assertEquals(JobStatus.FAILED, dao.get("other")!!.status)
        assertEquals(recorded, dao.get("other")!!.outputs())
        assertTrue(gallery.files.keys.containsAll(old.map { it.uri } + dao.get(ID)!!.outputs().map { it.uri }))

        gallery.beforePublish = {}
        assertEquals(1, dao.reset("other"))
        save(id = "other")
        assertEquals(JobStatus.SAVED, dao.get("other")!!.status)
        assertTrue("The last entry to need them replaces them", old.none { it.uri in gallery.files })
    }

    @Test fun filesOnRecordForAnotherEntryAreKeptWhateverItsStatus() = runBounded {
        for (status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.SAVING, JobStatus.RETRYING,
            JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)) {
            dao.insert(DownloadJob("other-$status", URL, status = status, outputsJson = encodeOutputs(old), requestKey = "other-$status"))
            dao.insert(DownloadJob("job-$status", URL, outputsJson = encodeOutputs(old), requestKey = "job-$status"))
            save(id = "job-$status")
            assertEquals(JobStatus.SAVED, dao.get("job-$status")!!.status)
            assertTrue(status, gallery.removed.isEmpty())
            dao.outputs("other-$status", "[]")
        }
    }

    @Test fun rollbackKeepsAnIdenticalFileThisJobDidNotCreate() = runBounded {
        gallery.files.clear()
        val found = "content://media/external_primary/images/media/50"
        gallery.files[found] = "SnapTok-$ID-001"
        gallery.identical["SnapTok-$ID-001"] = found
        dao.insert(DownloadJob(ID, URL))
        gallery.beforePublish = { if (it == 2) throw IOException("No space left on device") }
        save()
        assertEquals(JobStatus.FAILED, dao.get(ID)!!.status)
        assertEquals("Only the file created here is rolled back", listOf(found), gallery.files.keys.toList())
        assertEquals(1, gallery.removed.size)
        assertTrue(dao.get(ID)!!.outputs().isEmpty())

        gallery.beforePublish = {}
        assertEquals(1, dao.reset(ID))
        save()
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertEquals(found, dao.get(ID)!!.mediaUri)
    }

    private companion object {
        /** As the album downloader labels its files. */
        fun label(number: Int, count: Int) = if (number == 1) "$count photos · Old" else "$number/$count · Old"
        const val ID = "album"
        const val POST = "TikTok:1234567890"
        const val URL = "https://www.tiktok.com/@author/photo/1234567890"
    }
}
