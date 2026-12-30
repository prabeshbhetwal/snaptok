package app.snaptok.download

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.snaptok.data.DownloadJob
import app.snaptok.data.StorageManager
import app.snaptok.data.exportCopy
import app.snaptok.data.outputs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageValidationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun matchesPublishedFileChecksEveryByteIncludingTailChunks() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val source = folder.newFile("source.bin")
        val matching = folder.newFile("matching.bin")
        val modifiedTail = folder.newFile("modified-tail.bin")
        val payload = ByteArray(70_000) { (it % 251).toByte() }
        source.writeBytes(payload)
        matching.writeBytes(payload)
        modifiedTail.writeBytes(payload.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() })

        assertTrue(app.contentResolver.matchesPublishedFile(Uri.fromFile(matching), source))
        assertFalse(app.contentResolver.matchesPublishedFile(Uri.fromFile(modifiedTail), source))
    }

    @Test fun nonTreeSafUriFailsWithDestinationUnavailableException() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertThrows(DestinationUnavailableException::class.java) {
            runBlocking {
                FolderStorage(app).labelAndValidate(Uri.parse("content://com.android.externalstorage.documents/document/primary:Movies"))
            }
        }
    }

    @Test fun safDisplayLabelNeverDuplicatesSubfolderAcrossRepeatRepairs() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val storage = FolderStorage(app)

        // Synthetic/non-externalstorage provider fallback strips an already-appended subfolder.
        assertEquals(
            "Folder · Videos/YouTube",
            storage.displayDestinationLabel("content://review/tree/videos", "Folder · Videos", "YouTube", "YouTube"),
        )
        assertEquals(
            "Folder · Videos/YouTube",
            storage.displayDestinationLabel("content://review/tree/videos", "Folder · Videos/YouTube", "YouTube", "YouTube"),
        )
        assertEquals(
            "Folder · Videos/YouTube",
            storage.displayDestinationLabel("content://review/tree/videos", "Folder · Videos/YouTube/YouTube", "YouTube", "YouTube"),
        )
        // Creator subfolder change replaces the prior subfolder rather than nesting both.
        assertEquals(
            "Folder · Videos/NewCreator",
            storage.displayDestinationLabel("content://review/tree/videos", "Folder · Videos/OldCreator", "NewCreator", "OldCreator"),
        )
        // Real externalstorage tree URI whose own folder ends with YouTube preserves its base path without duplicating on repeat.
        val treeEndingInYouTube = "content://com.android.externalstorage.documents/tree/primary%3AMovies%2FYouTube"
        assertEquals(
            "Folder · Movies/YouTube/YouTube",
            storage.displayDestinationLabel(treeEndingInYouTube, "Folder · Movies/YouTube", "YouTube", "YouTube"),
        )
        assertEquals(
            "Folder · Movies/YouTube/YouTube",
            storage.displayDestinationLabel(treeEndingInYouTube, "Folder · Movies/YouTube/YouTube", "YouTube", "YouTube"),
        )
    }

    @Test fun fallbackMimeTypeMatchesContainerAndAudioFormat() {
        val mkv = DownloadJob(
            id = "mkv",
            url = "https://www.tiktok.com/@a/video/1",
            mediaUri = "content://media/external/video/media/1",
            container = "mkv",
        )
        val mp3 = DownloadJob(
            id = "mp3",
            url = "https://www.tiktok.com/@a/video/2",
            mediaUri = "content://media/external/audio/media/2",
            audioOnly = true,
            audioFormat = "mp3",
        )
        val opus = mp3.copy(id = "opus", requestKey = "opus", audioFormat = "opus")
        assertEquals("video/x-matroska", mkv.outputs().single().mimeType)
        assertEquals("audio/mpeg", mp3.outputs().single().mimeType)
        assertEquals("audio/ogg", opus.outputs().single().mimeType)
        assertEquals("video/mp4", mkv.exportCopy("exp-v", audio = false).copy(mediaUri = "content://v").outputs().single().mimeType)
        assertEquals("audio/mp4", mp3.exportCopy("exp-a", audio = true).copy(mediaUri = "content://a").outputs().single().mimeType)
    }

    @Test fun cleanOrphanedExportsRemovesOnlyExportFiles() {
        val dir = folder.newFolder("cache-test")
        val exp1 = dir.resolve("export-abc.mp4").apply { writeText("12345") }
        val exp2 = dir.resolve("export-def.m4a").apply { writeText("678") }
        val keep = dir.resolve("other-file.tmp").apply { writeText("keep") }

        val cleared = StorageManager.cleanOrphanedExports(dir)
        assertEquals(8L, cleared)
        assertFalse(exp1.exists())
        assertFalse(exp2.exists())
        assertTrue(keep.exists())

        val now = 1_000_000L
        val fresh = dir.resolve("export-active.mp4").apply { writeText("live"); setLastModified(now - 5_000L) }
        val stale = dir.resolve("export-stale.mp4").apply { writeText("olddata"); setLastModified(now - 120_000L) }
        val startupCleared = StorageManager.cleanOrphanedExports(dir, minAgeMs = 60_000L, nowMs = now)
        assertEquals(7L, startupCleared)
        assertTrue("Fresh active export must not be removed by startup sweep", fresh.exists())
        assertFalse("Stale orphaned export must be removed by startup sweep", stale.exists())
    }
}
