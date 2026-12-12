package app.snaptok.download

import app.snaptok.data.DownloadJob
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MediaNamingTest {
    private val video = DownloadedVideo(
        file = File("video.mp4"),
        title = "Titanium Motion: A/B * Test?",
        creator = "@prabesh/dev",
    )

    @Test fun defaultTemplateMatchesLegacyV1NamingExactly() {
        val job = DownloadJob(id = "abc-123456", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals("SnapTok-abc-123456.mp4", MediaNaming.fileName(job, video))
        assertNull(MediaNaming.subfolder(job, video))
        assertEquals("Movies/SnapTok/", MediaNaming.relativeMediaStorePath("Movies/SnapTok", null))
    }

    @Test fun humanReadableTemplatesSanitiseIllegalCharsAndPreserveAlbumUniqueness() {
        val job = DownloadJob(
            id = "550e8400-e29b-41d4-a716-446655440000-002",
            url = "https://www.tiktok.com/@creator/photo/1234567890",
            filenameTemplate = MediaNaming.TEMPLATE_CREATOR_TITLE,
            subfolderMode = MediaNaming.SUBFOLDER_CREATOR,
        )
        val photo = DownloadedVideo(File("two.jpg"), title = "../Evil:Title*", creator = "Jane/Doe", photo = true)
        val fileName = MediaNaming.fileName(job, photo)
        assertFalse(fileName.contains('/'))
        assertFalse(fileName.contains(':'))
        assertFalse(fileName.contains('*'))
        assertFalse(fileName.contains(".."))
        assertTrue(fileName.endsWith("-002.jpg"))
        assertTrue(fileName.startsWith("Jane Doe - "))

        val sub = MediaNaming.subfolder(job, photo)
        assertEquals("Jane Doe", sub)
        assertEquals("Pictures/SnapTok/Jane Doe/", MediaNaming.relativeMediaStorePath("Pictures/SnapTok", sub))
    }

    @Test fun platformSubfolderMapsOtherHttpsToWeb() {
        val job = DownloadJob(
            id = "web-1",
            url = "https://cdn.example.org/video/42",
            subfolderMode = MediaNaming.SUBFOLDER_PLATFORM,
        )
        assertEquals("Web", MediaNaming.subfolder(job, video))
    }

    @Test fun previewExamplesCoverEveryTemplateId() {
        MediaNaming.TEMPLATES.forEach { (id, _) ->
            val example = MediaNaming.previewExample(id)
            assertTrue(example.endsWith(".mp4"))
            assertFalse(example.isBlank())
        }
    }
}
