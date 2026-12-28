package app.snaptok.download

import app.snaptok.core.VideoQuality
import app.snaptok.data.DownloadJob
import app.snaptok.data.VIDEO_CONTAINERS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test fun containerFollowsTheStreamsOnlyWhenTheUserAllowsIt() {
        val directory = File("staging")
        fun value(container: String, flag: String): String {
            val options = nativeDownloadOptions(DownloadJob("fixture", "fixture", container = container), directory)
            return options[options.indexOf(flag) + 1]
        }
        assertEquals("webm/mp4", value("auto", "--merge-output-format"))
        assertEquals("webm>webm/mp4", value("auto", "--remux-video"))
        for (fixed in listOf("mp4", "mkv")) {
            assertEquals(fixed, value(fixed, "--merge-output-format"))
            assertEquals(fixed, value(fixed, "--remux-video"))
        }
        for (container in VIDEO_CONTAINERS) assertEquals("SnapTokPlan:when=pre_process;container=$container;height=0", value(container, "--use-postprocessor"))
        assertEquals("Queued jobs keep MP4", "mp4", DownloadJob("fixture", "fixture").container)
    }

    @Test fun fileMustBeInTheContainerThatItsNamePromises() {
        val directory = File.createTempFile("container-", "").apply { delete(); mkdirs() }
        try {
            fun file(name: String, header: String) = File(directory, name).apply { writeBytes((header + "x".repeat(2000)).toByteArray(Charsets.ISO_8859_1)) }
            val mp4 = "\u0000\u0000\u0000\u0020ftypisom"
            val webm = "\u001A\u0045\u00DF\u00A3\u0001\u0000\u0042\u0082\u0084webm"
            val mkv = webm.replace("webm", "matroska")
            assertTrue(containerMatchesExtension(file("a.mp4", mp4)))
            assertTrue(containerMatchesExtension(file("a.m4a", mp4)))
            assertTrue(containerMatchesExtension(file("a.webm", webm)))
            assertTrue(containerMatchesExtension(file("a.mkv", mkv)))
            for ((name, header) in listOf("b.mp4" to webm, "c.mp4" to "\u0047\u0040\u0011", "b.webm" to mp4, "c.webm" to mkv, "b.mkv" to webm)) {
                assertFalse(name, containerMatchesExtension(file(name, header)))
                assertThrows(name, MediaVerificationException::class.java) { verifyNativeOutput(File(directory, name), false, 10_000, null, "") }
            }
            assertThrows("MP4 was chosen", MediaVerificationException::class.java) {
                verifyNativeOutput(File(directory, "a.webm"), false, 10_000, null, "", container = "mp4")
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun audioOnlyRequestsKeepTheirFormatChoice() {
        val audio = DownloadJob("fixture", "fixture", audioOnly = true)
        val best = nativeDownloadOptions(audio, File("staging"))
        assertEquals("bestaudio/best", best[best.indexOf("-f") + 1])
        assertFalse("-S" in best)
        val limited = nativeDownloadOptions(audio.copy(qualityHeight = 720), File("staging"))
        assertEquals("res:720", limited[limited.indexOf("-S") + 1])
        assertFalse("--format-sort-force" in best || "--format-sort-force" in limited)
    }

    @Test fun videoOrderReplacesThePreferenceOfTheSource() {
        for (height in listOf(0, 1080)) {
            val options = nativeDownloadOptions(DownloadJob("fixture", "fixture", qualityHeight = height), File("staging"))
            assertTrue("yt-dlp would compare the preference before -S", "--format-sort-force" in options)
            assertEquals(VideoQuality.sort(height), options[options.indexOf("-S") + 1])
        }
    }

    @Test fun finishedWebmIsChosenOverLeftoverStreams() {
        val directory = File.createTempFile("staging-", "").apply { delete(); mkdirs() }
        try {
            File(directory, "video.f137.mp4").writeText("a much longer leftover stream")
            File(directory, "video.webm").writeText("finished")
            for (container in listOf("auto", "mp4")) {
                assertEquals("video.webm", resolveDownloadedMediaFile(directory, DownloadJob("fixture", "fixture", container = container)).name)
            }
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
