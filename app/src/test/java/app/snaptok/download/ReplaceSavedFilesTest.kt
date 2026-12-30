package app.snaptok.download

import android.content.Context
import android.net.Uri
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
    private lateinit var diskDir: File
    private val dao get() = db.downloads()
    private val old = (1..2).map { MediaOutput("content://media/external_primary/images/media/$it", "image/jpeg", label(it, 3), place = ItemPlace(POST, "", it, 3)) }
    private val gallery = Gallery()

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        diskDir = File(context.cacheDir, "replace-saved-test-${System.nanoTime()}").apply { mkdirs() }
        old.forEach { gallery.files[it.uri] = "SnapTok-$ID-00${it.uri.last()}" }
    }
    @After fun teardown() {
        db.close()
        diskDir.deleteRecursively()
    }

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
    private fun post(items: String, id: String = POST, ids: Boolean = true, type: String = "jpg", writeContent: Boolean = false) = object : DownloadEngine {
        override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
            if (writeContent) directory.mkdirs()
            val outputs = items.mapIndexed { index, item ->
                val file = File(directory, "$item.$type").also {
                    if (writeContent) it.writeText("content:$id:$item:$type")
                }
                DownloadedVideo(file, label(index + 1, items.length), sourceId = id, photo = type == "jpg",
                    place = ItemPlace(id, if (ids) "Fixture:$item" else "", index + 1, items.length))
            }
            return outputs.first().copy(extraOutputs = outputs.drop(1))
        }
    }

    /** Real-file publisher backed by [diskDir] so DownloadWorker exercises ContentResolver.matchesPublishedFile. */
    private inner class DiskGallery : VideoPublisher {
        val files = linkedMapOf<String, File>()
        val removed = mutableListOf<String>()
        var publishCalls = 0
        var beforePublish: suspend (Int) -> Unit = {}
        override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
            val dest = File(diskDir, "SnapTok-${job.id}.${video.extension}")
            if (dest.exists()) {
                if (dest.readBytes().contentEquals(video.file.readBytes())) {
                    return Uri.fromFile(dest).toString()
                }
                throw DestinationConflictException("A conflicting file already exists")
            }
            beforePublish(++publishCalls)
            video.file.copyTo(dest)
            val uri = Uri.fromFile(dest).toString()
            files[uri] = dest
            return uri
        }
        override suspend fun publishFile(job: DownloadJob, video: DownloadedVideo): PublishedFile {
            val dest = File(diskDir, "SnapTok-${job.id}.${video.extension}")
            if (dest.exists()) {
                if (dest.readBytes().contentEquals(video.file.readBytes())) {
                    return PublishedFile(Uri.fromFile(dest).toString(), created = false)
                }
                throw DestinationConflictException("A conflicting file already exists")
            }
            return PublishedFile(publish(job, video), created = true)
        }
        override suspend fun remove(uri: String) {
            files.remove(uri)?.delete()
            removed += uri
        }
        override suspend fun isMissing(uri: String) = files[uri]?.isFile != true
    }

    private suspend fun saveAgain(engine: DownloadEngine, publisher: VideoPublisher = gallery): DownloadJob {
        if (dao.get(ID) == null) dao.insert(DownloadJob(ID, URL)) else assertEquals(1, dao.missing(ID))
        save(engine = engine, publisher = publisher)
        return dao.get(ID)!!.also { job ->
            assertEquals(JobStatus.SAVED, job.status)
            if (publisher === gallery) {
                assertEquals("Every file on disk is on record and the other way round", gallery.files.keys, job.outputs().map { it.uri }.toSet())
            }
            assertEquals(job.outputs().first().uri, job.mediaUri)
            assertTrue(job.outputs().none { it.unfinished })
            assertFalse("The new items come first", job.outputs().dropWhile { !it.kept }.any { !it.kept })
        }
    }
    private fun DownloadJob.kept() = outputs().filter { it.kept }.map { it.uri }

    @Test fun savingTheSamePostAgainReusesIdenticalFilesAndNeverAutoDeletesOriginals() = runBounded {
        // When byte equality is proven, repeating the same save reuses every file without accumulating duplicates or deleting originals.
        val disk = DiskGallery()
        for (ids in listOf(true, false)) {
            disk.files.clear()
            disk.removed.clear()
            disk.publishCalls = 0
            val first = saveAgain(post("abc", ids = ids, writeContent = true), disk).outputs().map { it.uri }
            assertEquals(3, disk.publishCalls)
            val again = saveAgain(post("abc", ids = ids, writeContent = true), disk)
            assertEquals(first, again.outputs().map { it.uri })
            assertTrue(again.kept().isEmpty())
            assertTrue("Reused originals must never be deleted", disk.removed.isEmpty())
            assertEquals("Identical files must not be re-published", 3, disk.publishCalls)
            val longer = saveAgain(post("abcd", ids = ids, writeContent = true), disk)
            assertEquals("A longer post reuses the earlier 3 and adds only the 4th", 4, longer.outputs().size)
            assertEquals(4, disk.publishCalls)
            assertEquals(1, dao.missing(ID))
            dao.outputs(ID, "[]")
            disk.files.values.forEach { it.delete() }
            assertEquals(1, dao.cancel(ID))
            assertEquals(1, dao.removeFinished(ID))
        }

        // When byte equality cannot be proven, previously published originals are kept separately even if item ids match.
        gallery.files.clear()
        val unverifiedFirst = saveAgain(post("abc", ids = true)).outputs().map { it.uri }
        val unverifiedAgain = saveAgain(post("abc", ids = true))
        assertEquals(6, unverifiedAgain.outputs().size)
        assertEquals(unverifiedFirst, unverifiedAgain.kept())
        assertTrue("Unverified previously published originals must not be auto-deleted", gallery.removed.isEmpty())
    }

    @Test fun itemRemovedAtTheSourceKeepsItsOldCopyOnceHoweverOftenThePostIsSaved() = runBounded {
        val disk = DiskGallery()
        val (a, b, c) = saveAgain(post("abc", writeContent = true), disk).outputs().map { it.uri }
        val shorter = saveAgain(post("ac", writeContent = true), disk)
        assertEquals(3, shorter.outputs().size)
        assertEquals(listOf(b), shorter.kept())
        assertEquals(listOf(a, c), shorter.outputs().filterNot { it.kept }.map { it.uri })
        assertTrue("Existing unchanged originals are reused, not deleted", disk.removed.isEmpty())
        assertEquals("The album shows it", shorter.outputs(), AlbumMedia(shorter.outputs()).pages)

        repeat(2) {
            val again = saveAgain(post("ac", writeContent = true), disk)
            assertEquals(3, again.outputs().size)
            assertEquals(listOf(b), again.kept())
            assertEquals("No identical copies accumulate across repairs", 3, disk.publishCalls)
        }

        // A failed attempt neither loses it nor offers it as a partial file.
        val recorded = dao.get(ID)!!.outputs()
        disk.beforePublish = { throw IOException("No space left on device") }
        assertEquals(1, dao.missing(ID))
        save(engine = post("ad", writeContent = true), publisher = disk)
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertEquals(recorded, failed.outputs())
        assertTrue(failed.unfinishedOutputs().isEmpty())
        disk.beforePublish = {}
        assertEquals(1, dao.reset(ID))
        save(engine = post("abc", writeContent = true), publisher = disk)
        val restored = dao.get(ID)!!
        assertEquals(3, restored.outputs().size)
        assertTrue("The item is back and reused directly, so kept is empty", restored.kept().isEmpty())
        assertTrue("The restored original was reused, not deleted", b in disk.files)
        assertTrue(disk.removed.isEmpty())
    }

    @Test fun shorterPostWithoutItemIdsReplacesNothing() = runBounded {
        val disk = DiskGallery()
        val first = saveAgain(post("abc", ids = false, writeContent = true), disk).outputs().map { it.uri }
        repeat(3) {
            val shorter = saveAgain(post("ac", ids = false, writeContent = true), disk)
            assertEquals(listOf(first[1]), shorter.kept())
            assertEquals(3, shorter.outputs().size)
        }
        val longer = saveAgain(post("xyz", ids = false, writeContent = true), disk)
        assertEquals("Distinct originals stay preserved separately", first.toSet(), longer.kept().toSet())
        assertEquals(6, longer.outputs().size)
        assertTrue(disk.removed.isEmpty())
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
        val disk = DiskGallery()
        val legacyFiles = (1..4).map { index ->
            File(diskDir, "legacy-$index.${if (index == 4) "mp4" else "jpg"}").apply { writeText("legacy-$index") }
        }
        val copies = (0..2).map { index ->
            val uri = Uri.fromFile(legacyFiles[index]).toString().also { disk.files[it] = legacyFiles[index] }
            MediaOutput(uri, "image/jpeg", label(index + 1, 3))
        }
        val slideshowUri = Uri.fromFile(legacyFiles[3]).toString().also { disk.files[it] = legacyFiles[3] }
        val slideshow = MediaOutput(slideshowUri, "video/mp4", "3 photos · Slideshow · Old")
        val recorded = (listOf(slideshow, copies[0].copy(label = "1/3 · Old")) + copies.drop(1)).map { it.copy(place = null) }
        dao.insert(DownloadJob(ID, "https://www.instagram.com/p/Fixture/", status = JobStatus.SAVED, sourceId = "Instagram:380938676958",
            mediaUri = slideshow.uri, outputsJson = encodeOutputs(recorded)))
        val saved = saveAgain(post("bcd", id = "Instagram:380938676958", writeContent = true), disk)
        assertEquals("The only copy of the removed item is among them", recorded.map { it.uri }, saved.kept())
        assertTrue(disk.removed.isEmpty())

        // Identical files are reused on repeat repairs, so the copies do not multiply.
        val again = saveAgain(post("bcd", id = "Instagram:380938676958", writeContent = true), disk)
        assertEquals(recorded.map { it.uri }, again.kept())
        assertEquals(7, again.outputs().size)
        assertTrue(disk.removed.isEmpty())
    }

    @Test fun albumOfAnOlderVersionKeepsEveryDistinctVisibleFile() = runBounded {
        // Previously published legacy originals are never auto-deleted even on a fixed post when equality cannot be proven.
        dao.insert(DownloadJob(ID, URL, status = JobStatus.SAVED, sourceId = POST, mediaUri = old[0].uri,
            outputsJson = encodeOutputs(old.map { it.copy(place = null) })))
        val saved = saveAgain(post("abc", ids = false))
        assertEquals(5, saved.outputs().size)
        assertEquals(old.map { it.uri }, saved.kept())
        assertTrue(gallery.removed.isEmpty())

        // An interrupted attempt may have put the only copy of an item in the gallery.
        val unfinishedId = "legacy-unfinished"
        val partials = (10..11).mapIndexed { index, num ->
            val uri = "content://media/external_primary/images/media/$num"
            gallery.files[uri] = "SnapTok-$unfinishedId-00${index + 1}"
            MediaOutput(uri, "image/jpeg", label(index + 1, 3), unfinished = true)
        }
        dao.insert(DownloadJob(unfinishedId, URL, status = JobStatus.FAILED, sourceId = POST, requestKey = unfinishedId,
            outputsJson = encodeOutputs(partials)))
        assertEquals(1, dao.reset(unfinishedId))
        save(id = unfinishedId, engine = post("abc", ids = false))
        val cleaned = dao.get(unfinishedId)!!
        assertEquals(JobStatus.SAVED, cleaned.status)
        assertEquals(5, cleaned.outputs().size)
        assertEquals(partials.map { it.uri }, cleaned.kept())
        assertTrue(gallery.removed.isEmpty())
    }

    @Test fun identicalPhotosStayDistinctWhenTheFirstOneIsMissing() = runBounded {
        val disk = DiskGallery()
        val first = saveAgain(post("ab", writeContent = true), disk)
        val (a, b) = first.outputs().map { it.uri }
        disk.files.remove(a)!!.delete()
        disk.files.getValue(b).writeText("content:$POST:a:jpg")
        val repaired = saveAgain(post("aa", writeContent = true), disk)
        val current = repaired.outputs().filterNot { it.kept }
        assertEquals(2, current.size)
        assertEquals(2, current.map { it.uri }.distinct().size)
        assertTrue(current.all { disk.files.getValue(it.uri).isFile })
    }

    @Test fun oldFileThatIsGoneIsNotKeptOnRecord() = runBounded {
        val disk = DiskGallery()
        val (_, b, _) = saveAgain(post("abc", writeContent = true), disk).outputs().map { it.uri }
        disk.files.remove(b)?.delete()
        val shorter = saveAgain(post("ac", writeContent = true), disk)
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
    private suspend fun endedWithFiles(status: String, unfinished: Boolean = false) {
        dao.insert(DownloadJob(ID, URL, status = status, outputsJson = encodeOutputs(old.map { it.copy(unfinished = unfinished) })))
        assertEquals(1, dao.reset(ID))
    }
    private suspend fun save(using: DownloadDao = dao, id: String = ID, engine: DownloadEngine = album, publisher: VideoPublisher = gallery) =
        TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id)).build()
            // The application sweeps cache/staging for its own database while this fixture uses a separate Room DB.
            .execute(using, engine, publisher, false, stagingDirectory = File(diskDir, "staging-$id"))
    private suspend fun assertOldFilesKept(recorded: List<MediaOutput>) {
        val job = dao.get(ID)!!
        assertNotEquals(JobStatus.SAVED, job.status)
        assertEquals(recorded, job.outputs())
        assertEquals("Only the earlier files remain", old.map { it.uri }, gallery.files.keys.toList())
        assertTrue(old.none { it.uri in gallery.removed })
    }

    @Test fun originalsAndVisiblePartialFilesAreNeverAutoDeleted() = runBounded {
        // Previously published originals survive even after the new save succeeds when equality cannot be proven.
        savedAlbumWithAMissingFile()
        gallery.beforePublish = { assertTrue(gallery.files.keys.containsAll(old.map { it.uri })) }
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(5, saved.outputs().size)
        assertEquals(old.map { it.uri }, saved.kept())
        assertTrue("Previously published originals must not be auto-deleted", gallery.removed.isEmpty())
        assertEquals(saved.outputs().first().uri, saved.mediaUri)

        // Different partial files also stay available after a successful repair.
        val partialId = "partial-only"
        val partials = (20..21).mapIndexed { index, num ->
            val uri = "content://media/external_primary/images/media/$num"
            gallery.files[uri] = "SnapTok-$partialId-00${index + 1}"
            MediaOutput(uri, "image/jpeg", label(index + 1, 3), unfinished = true, place = ItemPlace(POST, "", index + 1, 3))
        }
        dao.insert(DownloadJob(partialId, URL, status = JobStatus.FAILED, requestKey = partialId, outputsJson = encodeOutputs(partials)))
        assertEquals(1, dao.reset(partialId))
        gallery.beforeRemove = {
            val row = dao.get(partialId)!!
            assertEquals(JobStatus.SAVED, row.status)
            assertTrue(gallery.files.keys.containsAll(row.outputs().map { it.uri }))
        }
        save(id = partialId)
        val replaced = dao.get(partialId)!!
        assertEquals(JobStatus.SAVED, replaced.status)
        assertEquals(5, replaced.outputs().size)
        assertEquals(partials.map { it.uri }, replaced.kept())
        assertTrue(gallery.removed.isEmpty())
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
        val retained = old.map { it.uri } + failed.unfinishedOutputs().map { it.uri }
        val rolledBack = gallery.removed.toList()
        assertEquals(1, dao.reset(ID))
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals(3 + retained.size, saved.outputs().size)
        assertEquals(retained, saved.kept())
        assertEquals("Only new files from the failed attempt are rolled back", rolledBack, gallery.removed)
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
        endedWithFiles(JobStatus.FAILED, unfinished = true)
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
        assertEquals(saved.outputs().map { it.uri }.toSet(), gallery.files.keys)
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
        assertEquals(3, saved.outputs().count { !it.kept })
        assertEquals(interrupted.outputs().filter { it.uri in gallery.files }.map { it.uri }, saved.kept())
        assertEquals(saved.outputs().map { it.uri }.toSet(), gallery.files.keys)
    }

    @Test fun deniedRemovalOfAnOldFileDoesNotUndoTheSavedReplacements() = runBounded {
        endedWithFiles(JobStatus.FAILED, unfinished = true)
        gallery.beforeRemove = { if (it == old[0].uri) throw SecurityException("Folder access revoked") }
        save()
        val saved = dao.get(ID)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertTrue(gallery.files.keys.containsAll(saved.outputs().map { it.uri }))
        assertTrue(old.all { it.uri in gallery.files })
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
        val unfinishedOld = old.map { it.copy(unfinished = true) }
        dao.insert(DownloadJob(ID, URL, status = JobStatus.FAILED, outputsJson = encodeOutputs(unfinishedOld)))
        dao.insert(DownloadJob("other", URL, status = JobStatus.FAILED, outputsJson = encodeOutputs(unfinishedOld), requestKey = "other"))
        assertEquals(1, dao.reset(ID))
        assertEquals(1, dao.reset("other"))

        save()
        assertEquals(JobStatus.SAVED, dao.get(ID)!!.status)
        assertTrue("The other repair still needs the shared partials", gallery.files.keys.containsAll(old.map { it.uri }))

        var seen = 0
        gallery.beforePublish = { if (++seen == 2) throw IOException("No space left on device") }
        save(id = "other")
        assertEquals(JobStatus.FAILED, dao.get("other")!!.status)
        assertEquals(unfinishedOld, dao.get("other")!!.outputs())
        assertTrue(gallery.files.keys.containsAll(old.map { it.uri } + dao.get(ID)!!.outputs().map { it.uri }))

        gallery.beforePublish = {}
        assertEquals(1, dao.reset("other"))
        save(id = "other")
        assertEquals(JobStatus.SAVED, dao.get("other")!!.status)
        assertTrue("Repair keeps distinct partials even when all owners have been repaired", old.all { it.uri in gallery.files })
    }

    @Test fun filesOnRecordForAnotherEntryAreKeptWhateverItsStatus() = runBounded {
        val unfinishedOld = old.map { it.copy(unfinished = true) }
        for (status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.SAVING, JobStatus.RETRYING,
            JobStatus.SAVED, JobStatus.FAILED, JobStatus.CANCELLED)) {
            dao.insert(DownloadJob("other-$status", URL, status = status, outputsJson = encodeOutputs(old), requestKey = "other-$status"))
            dao.insert(DownloadJob("job-$status", URL, outputsJson = encodeOutputs(unfinishedOld), requestKey = "job-$status"))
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

    /** Regression for PRO-215 probe 87: missing subtitle repair keeps changed/unverified video and does not duplicate SAF subfolder label. */
    @Test fun missingSubtitleRepairKeepsChangedVideoAndDoesNotDuplicateSafSubfolderLabel() = runBounded {
        val youtubeUrl = "https://www.youtube.com/watch?v=abcdefghijk"
        val source = "Youtube:abcdefghijk"
        val earlier = "content://review/video"
        val missingSubtitle = "content://review/missing"
        val opts = DownloadOptions(
            downloadSubtitles = true,
            destinationTreeUri = "content://review/tree/videos",
            destinationLabel = "Folder · Videos",
            subfolderMode = "platform",
        )
        val place = ItemPlace(source, source, 1, 1)
        val recorded = listOf(
            MediaOutput(earlier, "video/mp4", "Video", place = place),
            MediaOutput(missingSubtitle, "text/vtt", "Subtitle", place = place.copy(id = "$source/en.vtt")),
        )
        val scheduler = object : DownloadScheduler {
            override suspend fun schedule(id: String, replace: Boolean) = Unit
            override suspend fun cancel(id: String) = Unit
        }
        val queue = DownloadQueue(dao, scheduler, fileExists = { it == earlier })
        queue.enqueue(youtubeUrl, opts)
        val id = dao.incomplete().single().id
        dao.metadata(id, "", "", source)
        dao.start(id, 1)
        dao.saving(id)
        dao.savedOutputs(id, "Video", earlier, encodeOutputs(recorded), "Folder · Videos/YouTube")
        assertEquals("Saved file missing — downloading again", queue.enqueue(youtubeUrl, opts))

        val engine = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit) =
                DownloadedVideo(
                    File(directory, "new.mp4"), "Video", sourceId = source, place = place,
                    extraOutputs = listOf(
                        DownloadedVideo(File(directory, "new.en.vtt"), "Subtitle", subtitle = true, place = place.copy(id = "$source/en.vtt")),
                    ),
                )
        }
        val calls = mutableListOf<String>()
        val publisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                if (!video.subtitle && job.id == "$id-001") {
                    calls += "different bytes"
                    throw DestinationConflictException("different file at original name")
                }
                return if (video.subtitle) "content://review/new-subs" else "content://review/new-video"
            }
            override suspend fun remove(uri: String) { calls += "remove $uri" }
            override suspend fun isMissing(uri: String) = uri == missingSubtitle
        }
        val worker = TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id)).build()
        worker.execute(dao, engine, publisher, false, attempts = queue.attempts)

        val saved = dao.get(id)!!
        assertEquals(JobStatus.SAVED, saved.status)
        assertEquals("different bytes", calls.first())
        assertFalse("Previously published original must not be auto-deleted", "remove $earlier" in calls)
        assertTrue("Earlier video must stay preserved as kept", saved.outputs().any { it.uri == earlier && it.kept })
        assertTrue("New video must be recorded as current", saved.outputs().any { it.uri == "content://review/new-video" && !it.kept })
        assertTrue("Repaired subtitle must be recorded as current", saved.outputs().any { it.uri == "content://review/new-subs" && !it.kept })
        assertFalse("Missing subtitle must not stay on record", saved.outputs().any { it.uri == missingSubtitle })
        assertEquals("Folder · Videos/YouTube", saved.destinationLabel)

        // Repeating repair must still keep the SAF subfolder label deduplicated.
        assertEquals(1, dao.missing(id))
        val secondWorker = TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to id)).build()
        secondWorker.execute(dao, engine, publisher, false, attempts = queue.attempts)
        assertEquals("Folder · Videos/YouTube", dao.get(id)!!.destinationLabel)
    }

    /** Verifies distinct retained files stay separate, identical bytes reuse without accumulation, and rollback never removes reused files. */
    @Test fun distinctRetainedFilesStaySeparateWhileIdenticalBytesReuseAndSurviveRollback() = runBounded {
        val disk = DiskGallery()
        val source = "Youtube:distinct123"
        val place = ItemPlace(source, source, 1, 1)
        fun singleVideo(bytes: String) = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                directory.mkdirs()
                val file = File(directory, "video.mp4").apply { writeText(bytes) }
                return DownloadedVideo(file, "Video", sourceId = source, place = place)
            }
        }

        // First save writes version-1.
        val v1Saved = saveAgain(singleVideo("version-1"), disk)
        val v1Uri = v1Saved.outputs().single().uri
        assertEquals(1, disk.publishCalls)

        // Repair with different bytes writes version-2 beside version-1 and keeps version-1 separately.
        val v2Saved = saveAgain(singleVideo("version-2"), disk)
        val v2Uri = v2Saved.outputs().first().uri
        assertNotEquals(v1Uri, v2Uri)
        assertEquals(listOf(v1Uri), v2Saved.kept())
        assertTrue(disk.removed.isEmpty())
        assertEquals(2, disk.publishCalls)

        // Repeat repair with version-2 reuses v2Uri without creating a third copy; v1Uri stays kept.
        val v2Again = saveAgain(singleVideo("version-2"), disk)
        assertEquals(v2Uri, v2Again.outputs().first().uri)
        assertEquals(listOf(v1Uri), v2Again.kept())
        assertEquals("No duplicate file published for identical version-2 bytes", 2, disk.publishCalls)

        // Repeat repair reverting to version-1 reuses v1Uri as current and keeps v2Uri separately.
        val v1Again = saveAgain(singleVideo("version-1"), disk)
        assertEquals(v1Uri, v1Again.outputs().first().uri)
        assertEquals(listOf(v2Uri), v1Again.kept())
        assertEquals("No duplicate file published for identical version-1 bytes", 2, disk.publishCalls)

        // Rollback during a multi-file repair removes only newly created outputs, never a reused or previously kept file.
        val multiEngine = object : DownloadEngine {
            override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                directory.mkdirs()
                val reused = File(directory, "1.mp4").apply { writeText("version-1") }
                val added = File(directory, "2.vtt").apply { writeText("WEBVTT\n\n00:00.000 --> 00:01.000\nHi\n") }
                val failing = File(directory, "3.vtt").apply { writeText("WEBVTT\n\n00:00.000 --> 00:01.000\nFail\n") }
                return DownloadedVideo(
                    reused, "Video", sourceId = source, place = place,
                    extraOutputs = listOf(
                        DownloadedVideo(added, "Sub 1", subtitle = true),
                        DownloadedVideo(failing, "Sub 2", subtitle = true),
                    ),
                )
            }
        }
        val callsBeforeRollback = disk.publishCalls
        disk.beforePublish = { count -> if (count == callsBeforeRollback + 2) throw IOException("No space left on device") }
        assertEquals(1, dao.missing(ID))
        save(engine = multiEngine, publisher = disk)
        val failed = dao.get(ID)!!
        assertEquals(JobStatus.FAILED, failed.status)
        assertTrue("Reused file must never be removed on rollback", v1Uri in disk.files && disk.files[v1Uri]!!.isFile)
        assertTrue("Kept file must never be removed on rollback", v2Uri in disk.files && disk.files[v2Uri]!!.isFile)
        assertEquals("Only the newly created subtitle is rolled back", 1, disk.removed.size)
        assertFalse(v1Uri in disk.removed)
        assertFalse(v2Uri in disk.removed)
        assertEquals(setOf(v1Uri, v2Uri), failed.outputs().map { it.uri }.toSet())
    }

    private companion object {
        /** As the album downloader labels its files. */
        fun label(number: Int, count: Int) = if (number == 1) "$count photos · Old" else "$number/$count · Old"
        const val ID = "album"
        const val POST = "TikTok:1234567890"
        const val URL = "https://www.tiktok.com/@author/photo/1234567890"
    }
}
