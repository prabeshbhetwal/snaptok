package app.snaptok.download

import android.content.Context
import android.content.ContentValues
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Build
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.snaptok.data.DownloadDatabase
import app.snaptok.data.DownloadJob
import app.snaptok.data.ItemPlace
import app.snaptok.data.JobStatus
import app.snaptok.data.outputs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class GalleryPublisherTest {
    @Test fun publishesPlayableVideoAndRecoversSameReceipt() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context: Context = instrumentation.targetContext
        val file = File(context.cacheDir, "publication-test.mp4")
        instrumentation.context.assets.open("sample.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        val job = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/video/1234567890")
        val publisher = GalleryPublisher(context)
        var uri: Uri? = null
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = context.contentResolver.insert(collection, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "SnapTok-${job.id}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SnapTok/")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        })!!
        try {
            val video = DownloadedVideo(file, "SnapTok publication test")
            val published = publisher.publishFile(job, video)
            assertTrue(published.created)
            uri = Uri.parse(published.uri)
            assertEquals(PublishedFile(uri.toString(), created = false), publisher.publishFile(job, video))
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Video.Media.DISPLAY_NAME} = ?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("SnapTok-${job.id}.mp4"))
                if (Build.VERSION.SDK_INT >= 30) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            @Suppress("DEPRECATION")
            val queryUri = if (Build.VERSION.SDK_INT == 29) MediaStore.setIncludePending(collection) else collection
            context.contentResolver.query(queryUri, arrayOf(MediaStore.Video.Media._ID), query, null)!!.use {
                assertEquals("No orphaned pending row or duplicate publication", 1, it.count)
            }
            context.contentResolver.query(uri, arrayOf(MediaStore.Video.Media.IS_PENDING, MediaStore.Video.Media.SIZE), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
                assertEquals(file.length(), it.getLong(1))
            }
            context.contentResolver.openInputStream(uri)!!.use { assertEquals(file.length(), it.readBytes().size.toLong()) }
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(ByteArray(file.length().toInt())) }
            try {
                publisher.publish(job, video)
                fail("A changed receipt was reused")
            } catch (_: DestinationUnavailableException) { }
        } finally {
            uri?.let { context.contentResolver.delete(it, null, null) }
            runCatching { context.contentResolver.delete(pending, null, null) }
            file.delete()
        }
    }

    @Test fun savingAnAlbumAgainKeepsSurvivingPhotosUntilReplacementsAreSaved() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val resolver = context.contentResolver
        val db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        val dao = db.downloads()
        val job = DownloadJob(UUID.randomUUID().toString(), "https://www.tiktok.com/@test/photo/1234567890")
        val gallery = GalleryPublisher(context)
        val published = mutableSetOf<String>()
        var failAt = 0
        var count = 0
        val publisher = object : VideoPublisher {
            override suspend fun publish(job: DownloadJob, video: DownloadedVideo): String {
                val uri = gallery.publish(job, video)
                published += uri
                if (++count == failAt) { gallery.remove(uri); throw java.io.IOException("No space left on device") }
                return uri
            }
            override suspend fun remove(uri: String) = gallery.remove(uri)
            override suspend fun isMissing(uri: String) = gallery.isMissing(uri)
        }
        // Startup cleanup owns the app's staging folder and does not know this job.
        val staging = File(context.cacheDir, "album-repair-test")
        suspend fun save(colour: Int, items: List<Int> = listOf(1, 2, 3)) {
            count = 0
            val engine = object : DownloadEngine {
                override suspend fun download(job: DownloadJob, directory: File, progress: (Int) -> Unit): DownloadedVideo {
                    directory.mkdirs()
                    val photos = items.map { index ->
                        val file = File(directory, "$index.png")
                        val bitmap = Bitmap.createBitmap(8, 8 * index, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        DownloadedVideo(file, "Photo $index", photo = true,
                            place = ItemPlace("Fixture:post", "Fixture:$index", items.indexOf(index) + 1, items.size))
                    }
                    return photos.first().copy(extraOutputs = photos.drop(1))
                }
            }
            TestListenableWorkerBuilder<DownloadWorker>(context, inputData = workDataOf("jobId" to job.id)).build()
                .execute(dao, engine, publisher, false, stagingDirectory = staging)
        }
        fun bytes(uri: String) = resolver.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }
        try {
            dao.insert(job)
            save(Color.RED)
            val first = dao.get(job.id)!!
            assertEquals(first.error, JobStatus.SAVED, first.status)
            val recorded = first.outputs()
            val survivors = recorded.take(2).associate { it.uri to bytes(it.uri) }
            gallery.remove(recorded[2].uri)
            assertEquals(1, dao.missing(job.id))

            failAt = 3
            save(Color.BLUE)
            val failed = dao.get(job.id)!!
            assertEquals(JobStatus.FAILED, failed.status)
            assertEquals(recorded, failed.outputs())
            survivors.forEach { (uri, content) -> assertArrayEquals(content, bytes(uri)) }

            failAt = 0
            assertEquals(1, dao.reset(job.id))
            save(Color.BLUE)
            val saved = dao.get(job.id)!!
            assertEquals(saved.error, JobStatus.SAVED, saved.status)
            assertEquals("New BLUE photos plus the 2 surviving RED originals stay preserved separately", 5, saved.outputs().map { it.uri }.distinct().size)
            saved.outputs().forEach { assertTrue(bytes(it.uri).isNotEmpty()) }
            assertEquals(survivors.keys, saved.outputs().filter { it.kept }.map { it.uri }.toSet())
            survivors.forEach { (uri, content) ->
                assertFalse("Previously published original must not be auto-deleted", gallery.isMissing(uri))
                assertArrayEquals(content, bytes(uri))
            }

            // Repeating the same BLUE save reuses the existing BLUE files without accumulating duplicates.
            assertEquals(1, dao.missing(job.id))
            save(Color.BLUE)
            val repeated = dao.get(job.id)!!
            assertEquals(JobStatus.SAVED, repeated.status)
            assertEquals(saved.outputs().map { it.uri }.toSet(), repeated.outputs().map { it.uri }.toSet())

            // The author removed the second photo, so its saved copy may be the only one left.
            val blueSecond = saved.outputs().first { !it.kept && it.label == "Photo 2" }.uri
            val blueSecondContent = bytes(blueSecond)
            assertEquals(1, dao.missing(job.id))
            save(Color.BLUE, items = listOf(1, 3))
            val shorter = dao.get(job.id)!!
            assertEquals(shorter.error, JobStatus.SAVED, shorter.status)
            assertEquals(5, shorter.outputs().size)
            assertTrue(blueSecond in shorter.outputs().filter { it.kept }.map { it.uri })
            assertArrayEquals("It still opens", blueSecondContent, bytes(blueSecond))
            assertFalse(gallery.isMissing(blueSecond))
        } finally {
            published.forEach { runCatching { resolver.delete(Uri.parse(it), null, null) } }
            staging.deleteRecursively()
            db.close()
        }
    }

    @Test fun invalidFileNeverPublishes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "invalid-test.mp4").apply { writeText("not a video") }
        try {
            GalleryPublisher(context).publish(DownloadJob(UUID.randomUUID().toString(), "unused"), DownloadedVideo(file, "Invalid"))
            fail("Invalid file was accepted")
        } catch (_: java.io.IOException) { }
        finally { file.delete() }
    }
}
