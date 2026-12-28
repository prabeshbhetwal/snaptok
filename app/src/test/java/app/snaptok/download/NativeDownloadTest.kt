package app.snaptok.download

import app.snaptok.data.DownloadJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class NativeDownloadTest {
    @Test fun progressDoesNotConsumeTheNativeOutputBudgetOrDiscardSkipReasons() {
        val progress = mutableListOf<Int>()
        val skip = "[download] File is larger than max-filesize"
        val stdout = NativeExtractor.ProcessLog(
            "[download]   0.1% of 2MiB\n[download] 100% of 2MiB\n$skip\n".byteInputStream(),
            progress::add,
        )
        try {
            stdout.join()
            assertEquals(listOf(0, 100), progress)
            assertEquals("$skip\n", stdout.collect())
        } finally {
            stdout.close()
        }
    }

    @Test fun containerFollowsTheStreamsUnlessMkvWasChosen() {
        val directory = File("staging")
        val mp4 = nativeDownloadOptions(DownloadJob("fixture", "fixture"), directory)
        assertEquals("webm/mp4", mp4[mp4.indexOf("--merge-output-format") + 1])
        assertEquals("webm>webm/mp4", mp4[mp4.indexOf("--remux-video") + 1])
        val mkv = nativeDownloadOptions(DownloadJob("fixture", "fixture", container = "mkv"), directory)
        assertEquals("mkv", mkv[mkv.indexOf("--merge-output-format") + 1])
        assertEquals("mkv", mkv[mkv.indexOf("--remux-video") + 1])
    }

    @Test fun audioOnlyRequestsKeepTheirFormatChoice() {
        val audio = DownloadJob("fixture", "fixture", audioOnly = true)
        val best = nativeDownloadOptions(audio, File("staging"))
        assertEquals("bestaudio/best", best[best.indexOf("-f") + 1])
        assertFalse("-S" in best)
        val limited = nativeDownloadOptions(audio.copy(qualityHeight = 720), File("staging"))
        assertEquals("res:720", limited[limited.indexOf("-S") + 1])
    }

    @Test fun finishedWebmIsChosenOverLeftoverStreams() {
        val directory = File.createTempFile("staging-", "").apply { delete(); mkdirs() }
        try {
            File(directory, "video.f137.mp4").writeText("a much longer leftover stream")
            File(directory, "video.webm").writeText("finished")
            assertEquals("video.webm", resolveDownloadedMediaFile(directory, DownloadJob("fixture", "fixture")).name)
        } finally { directory.deleteRecursively() }
    }

    @Test fun tiktokPhotoProbeRequiresAnUnselectedVideoWithAnExplicitNoFormatError() {
        val id = "123456789"
        val job = DownloadJob("fixture", "https://www.tiktok.com/@fixture/video/$id")
        val noFormats = "ERROR: [TikTok] $id: No video formats found!"
        assertEquals(id, nativeTikTokPhotoAliasId(job, noFormats))
        assertEquals(id, nativeTikTokPhotoAliasId(job, "ERROR: [TikTok] $id: Requested format is not available. Use --list-formats for a list of available formats"))
        assertNull(nativeTikTokPhotoAliasId(job.copy(itemIndex = 2), noFormats))
        assertNull(nativeTikTokPhotoAliasId(job.copy(audioOnly = true), noFormats))
        for (message in listOf(
            "ERROR: [TikTok] $id: HTTP Error 403: Forbidden",
            "ERROR: [TikTok] $id: No video formats found! This video is private",
            "ERROR: [TikTok] $id: This video is DRM protected",
            "ERROR: [Instagram] $id: No video formats found!",
            "ERROR: [TikTok] invalid: No video formats found!",
            "$noFormats\nERROR: [TikTok] $id: Login required",
        )) {
            assertNull(message, nativeTikTokPhotoAliasId(job, message))
        }
    }
}
