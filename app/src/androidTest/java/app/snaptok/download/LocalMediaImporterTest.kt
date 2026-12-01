package app.snaptok.download

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.snaptok.data.DownloadDatabase
import app.snaptok.data.DownloadOptions
import app.snaptok.data.JobStatus
import app.snaptok.data.outputs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class LocalMediaImporterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Test fun importsByteIdenticalVideoBeforeSavingAndSurvivesSourceRemoval() = runBlocking {
        val original = fixture("sample-av.mp4")
        val source = localFile("original.mp4", "video/mp4", original)
        val db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        val dao = db.downloads()
        val gallery = GalleryPublisher(context)
        var observedSaving = false
        val publisher = object : VideoPublisher by gallery {
            override suspend fun publish(job: app.snaptok.data.DownloadJob, video: DownloadedVideo): String {
                val unpublished = requireNotNull(dao.get(job.id))
                observedSaving = unpublished.status == JobStatus.SAVING && unpublished.mediaUri == null
                return gallery.publish(job, video)
            }
        }
        try {
            val importer = LocalMediaImporter(context, dao, publisher, Mutex())
            assertEquals(1, importer.importFiles(listOf(source), DownloadOptions()))
            assertTrue("Row must reach Saving before gallery publication", observedSaving)
            val saved = dao.all().single()
            assertEquals(JobStatus.SAVED, saved.status)
            assertEquals("snaptok:import", saved.url)
            assertTrue(saved.requestKey.startsWith("import:"))
            assertFalse(saved.requestKey.contains(source.toString()))
            val savedUri = Uri.parse(saved.outputs().single().uri)
            assertNotEquals(source, savedUri)
            assertArrayEquals(original, read(source))
            assertArrayEquals(original, read(savedUri))
            assertEquals(0, importer.importFiles(listOf(source), DownloadOptions()))
            assertEquals(1, dao.all().size)
            assertEquals(1, context.contentResolver.delete(source, null, null))
            assertArrayEquals(original, read(savedUri))
            MediaMetadataRetriever().use { decoder ->
                decoder.setDataSource(context, savedUri)
                assertEquals("yes", decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                val frame = requireNotNull(decoder.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
                frame.recycle()
            }
        } finally {
            cleanup(db, listOf(source))
        }
    }

    @Test fun rejectsRemoteUrisAndInvalidFileContentsWithoutPublishing() = runBlocking {
        val source = localFile("invalid.mp4", "video/mp4", ByteArray(2048))
        val db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        try {
            val importer = LocalMediaImporter(context, db.downloads(), GalleryPublisher(context), Mutex())
            try {
                importer.importFiles(listOf(Uri.parse("https://example.invalid/video.mp4")), DownloadOptions())
                fail("Sources must come from Android's file picker")
            } catch (_: IllegalArgumentException) { }
            try {
                importer.importFiles(listOf(source), DownloadOptions())
                fail("A claimed video with invalid bytes must fail validation")
            } catch (_: LocalMediaImportException) { }
            assertTrue(db.downloads().all().isEmpty())
        } finally {
            cleanup(db, listOf(source))
        }
    }

    @Test fun createsAnOrderedSlideshowWithExplicitLocalSoundtrackAndOriginals() = runBlocking {
        val red = photo(Color.RED)
        val blue = photo(Color.BLUE)
        val inputs = listOf(
            localFile("first.png", "image/png", red),
            localFile("second.png", "image/png", blue),
            localFile("music.m4a", "audio/mp4", fixture("audio-only.m4a")),
        )
        val db = Room.inMemoryDatabaseBuilder(context, DownloadDatabase::class.java).build()
        try {
            val importer = LocalMediaImporter(context, db.downloads(), GalleryPublisher(context), Mutex())
            val options = DownloadOptions(photoMode = "both", slideSeconds = 2)
            assertEquals(1, importer.importFiles(inputs.take(2), options, soundtrack = inputs.last()))
            val saved = db.downloads().all().single()
            val outputs = saved.outputs()
            assertEquals(listOf("video/mp4", "image/png", "image/png"), outputs.map { it.mimeType })
            assertTrue(saved.slideMusic)
            assertArrayEquals(red, read(Uri.parse(outputs[1].uri)))
            assertArrayEquals(blue, read(Uri.parse(outputs[2].uri)))
            MediaMetadataRetriever().use { decoder ->
                decoder.setDataSource(context, Uri.parse(outputs.first().uri))
                assertEquals("yes", decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                for ((time, expectsRed) in listOf(500_000L to true, 2_500_000L to false)) {
                    val frame = requireNotNull(decoder.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        val pixel = frame.getPixel(frame.width / 2, frame.height / 2)
                        assertEquals(expectsRed, Color.red(pixel) > Color.blue(pixel))
                    } finally { frame.recycle() }
                }
            }
        } finally {
            cleanup(db, inputs)
        }
    }

    private fun fixture(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }

    private fun localFile(name: String, mime: String, bytes: ByteArray): Uri {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(context.contentResolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${UUID.randomUUID()}-$name")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/SnapTokImportFixture/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(bytes) }
            return uri
        } catch (error: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }
    }

    private fun read(uri: Uri): ByteArray =
        requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }

    private fun photo(colour: Int): ByteArray = ByteArrayOutputStream().use { bytes ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(colour)
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            bytes.toByteArray()
        } finally { bitmap.recycle() }
    }

    private suspend fun cleanup(db: DownloadDatabase, inputs: List<Uri>) {
        try {
            db.downloads().all().flatMap { it.outputs() }.map { Uri.parse(it.uri) }.plus(inputs)
                .distinct().forEach { runCatching { context.contentResolver.delete(it, null, null) } }
        } finally { db.close() }
    }
}
