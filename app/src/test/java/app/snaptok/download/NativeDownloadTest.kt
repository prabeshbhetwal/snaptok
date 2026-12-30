package app.snaptok.download

import app.snaptok.core.FailurePolicy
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
import java.io.IOException

class NativeDownloadTest {
    @Test fun progressDoesNotConsumeTheNativeOutputBudgetOrDiscardSkipReasons() {
        val details = mutableListOf<TransferDetails>()
        val progress = TransferProgress(details::add)
        val mark = progress.options[1].removePrefix("download:").substringBefore(' ')
        val skip = "[download] File is larger than max-filesize"
        val stdout = NativeExtractor.ProcessLog(
            ("$mark D downloading NA NA 2048 2097152 NA NA NA\n" +
                "$mark D finished NA NA 2097152 2097152 NA 1000.5 NA\n$skip\n").byteInputStream(),
            progress,
        )
        try {
            assertTrue(stdout.join())
            assertEquals(3L, stdout.lines)
            assertEquals(listOf(0, 100), details.map { it.percent })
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
        for (format in listOf("m4a", "original")) {
            val options = nativeDownloadOptions(audio.copy(audioFormat = format), File("staging"))
            assertEquals("Known silent formats are refused", "bestaudio/best[acodec!=?none]", options[options.indexOf("-f") + 1])
            assertEquals("yt-dlp must never convert original audio", format == "m4a", "--extract-audio" in options)
            assertEquals(format == "m4a", options.getOrNull(options.indexOf("--audio-format") + 1) == "m4a")
        }
        assertFalse("-S" in best)
        val limited = nativeDownloadOptions(audio.copy(qualityHeight = 720), File("staging"))
        assertEquals("res:720", limited[limited.indexOf("-S") + 1])
        assertFalse("--format-sort-force" in best || "--format-sort-force" in limited)
    }

    @Test fun audioFilesKeepTheirRealTypeAndExtension() {
        for ((extension, type) in AUDIO_MIME_TYPES) {
            val audio = DownloadedVideo(File("video.$extension"), "Audio", audioOnly = true)
            assertEquals(extension, audio.extension)
            assertEquals(type, audio.mimeType)
        }
        assertEquals("audio/x-wav", DownloadedVideo(File("video.wav"), "Audio", audioOnly = true).mimeType)

        val directory = File.createTempFile("audio-", "").apply { delete(); mkdirs() }
        try {
            fun file(name: String, header: String) = File(directory, name).apply { writeBytes((header + "x".repeat(200)).toByteArray(Charsets.ISO_8859_1)) }
            val wav = "RIFF\u0024\u0000\u0000\u0000WAVEfmt "
            assertTrue(containerMatchesExtension(file("a.wav", wav)))
            assertTrue(containerMatchesExtension(file("a.opus", "OggS")))
            assertTrue(containerMatchesExtension(file("a.flac", "fLaC")))
            for ((name, header) in listOf("b.wav" to "RIFF\u0024\u0000\u0000\u0000AVI LIST", "c.wav" to "OggS", "b.opus" to wav, "b.flac" to wav, "b.m4a" to wav)) {
                assertFalse(name, containerMatchesExtension(file(name, header)))
            }
            val unnamed = assertThrows(IOException::class.java) { verifyNativeOutput(file("a.aiff", "FORM"), true, 10_000, null, "") }
            assertFalse("Another attempt gives the same file", FailurePolicy.classify(unnamed).retryable)
        } finally { directory.deleteRecursively() }
    }

    @Test fun aSilentSourceIsReportedOnceAndOnlyForAudioJobs() {
        val audio = DownloadJob("fixture", "fixture", audioOnly = true, audioFormat = "original")
        val refused = listOf(
            "ERROR: [generic] fixture: Requested format is not available. Use --list-formats for a list of available formats",
            "ERROR: Postprocessing: WARNING: unable to obtain file audio codec with ffprobe",
        )
        for (message in refused) {
            val failure = FailurePolicy.classify(requireNotNull(audioSourceFailure(audio, message)))
            assertFalse(message, failure.retryable)
            assertTrue(failure.message, "audio" in failure.message)
            assertNull(message, audioSourceFailure(audio.copy(audioOnly = false), message))
        }
        for (message in listOf(
            "ERROR: Postprocessing: audio conversion failed: No space left on device",
            "ERROR: [generic] fixture: HTTP Error 503: Service Unavailable",
            "WARNING: Requested format is not available",
        )) assertNull(message, audioSourceFailure(audio, message))
    }

    @Test fun theSizeLimitCoversSidecarsToo() {
        val directory = File.createTempFile("limit-", "").apply { delete(); mkdirs() }
        try {
            // The container is wrong on purpose: that check comes after the size, and needs no Android decoder.
            val video = File(directory, "video.mp4").apply { writeBytes(ByteArray(900)) }
            val subtitle = File(directory, "video.en.vtt").apply { writeBytes(ByteArray(101)) }
            fun verify(limit: Long) = verifyNativeOutput(video, false, limit, null, "", sidecars = listOf(subtitle))
            val tooLarge = assertThrows(IllegalStateException::class.java) { verify(1_000) }
            assertTrue(FailurePolicy.classify(tooLarge).message.contains("file size limit"))
            assertThrows(MediaVerificationException::class.java) { verify(1_001) }
        } finally { directory.deleteRecursively() }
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
