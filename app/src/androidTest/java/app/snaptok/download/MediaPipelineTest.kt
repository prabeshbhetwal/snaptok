package app.snaptok.download

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.snaptok.data.DownloadJob
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

class MediaPipelineTest {
    @Test fun nativeMergerCombinesSeparateAudioAndVideo() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val root = File(context.cacheDir, "merge-fixture").apply { mkdirs() }
        try {
            for (name in listOf("video-only.mp4", "audio-only.m4a")) instrument.context.assets.open(name).use { input -> File(root,name).outputStream().use { input.copyTo(it) } }
            val info = JSONObject().put("id", "fixture").put("title", "Merge fixture").put("extractor", "generic").put("extractor_key", "Generic")
                .put("formats", JSONArray().put(JSONObject().put("format_id", "video").put("url", File(root,"video-only.mp4").toURI().toString()).put("ext", "mp4").put("vcodec", "avc1").put("acodec", "none").put("width",320).put("height",240))
                    .put(JSONObject().put("format_id", "audio").put("url",File(root,"audio-only.m4a").toURI().toString()).put("ext","m4a").put("vcodec","none").put("acodec","aac")))
            val metadata = File(root, "info.json").apply { writeText(info.toString()) }
            val output = File(root, "video.mp4")
            val arguments = nativeDownloadOptions(DownloadJob("fixture", "fixture"), root) +
                listOf("--load-info-json", metadata.absolutePath, "--enable-file-urls")
            val stdout = NativeExtractor(context).execute(arguments)
            verifyNativeOutput(output, audioOnly = false, maxBytes = 10_000_000, metadata = info, extractorOutput = stdout)
            MediaMetadataRetriever().use { media -> media.setDataSource(output.absolutePath)
                assertEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun nativeDownloadKeepsSoundWhenTheOnlyMp4FormatIsSilent() = withVerificationFixtures { root ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val av = File(root, "with-sound.mkv")
        val encoder = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val remux = ProcessBuilder(encoder.absolutePath, "-nostdin", "-v", "error", "-i",
            File(root, "sample-av.mp4").absolutePath, "-c", "copy", av.absolutePath).redirectErrorStream(true).start()
        val remuxLog = remux.inputStream.bufferedReader().use { it.readText() }
        assertEquals(remuxLog, 0, remux.waitFor())
        fun format(file: File, id: String, audio: String) = JSONObject()
            .put("format_id", id).put("url", file.toURI().toString()).put("ext", file.extension)
            .put("width", 320).put("height", 240).put("vcodec", "avc1").put("acodec", audio)
        val info = JSONObject().put("id", "fixture").put("title", "Audio fallback")
            .put("extractor", "generic").put("extractor_key", "Generic")
            .put("formats", JSONArray().put(format(av, "with-sound", "aac"))
                .put(format(File(root, "video-only.mp4"), "silent", "none")))
        val metadata = File(root, "source.json").apply { writeText(info.toString()) }
        val options = nativeDownloadOptions(DownloadJob("fixture", "fixture"), root)
        val stdout = NativeExtractor(context).execute(options + listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath))
        val selected = JSONObject(File(root, "video.info.json").readText())
        assertEquals("with-sound", selected.getString("format_id"))
        verifyNativeOutput(File(root, "video.mp4"), false, 10_000_000, selected, stdout)
    }

    @Test fun nativeDownloadKeepsVp9AndOpusInAPlayableWebm() = withVerificationFixtures { root ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = post("fixture", listOf(
            format("mp4", "video-only.mp4", root, 320, 240, "avc1.42001E"),
            format("aud-aac", "audio-only.m4a", root, audio = "mp4a.40.2"),
            format("vp9", "video-only-vp9.webm", root, 640, 480, "vp9"),
            format("aud-opus", "audio-only-opus.webm", root, audio = "opus"),
        ))
        val metadata = File(root, "source.json").apply { writeText(info.toString()) }
        val job = DownloadJob(UUID.randomUUID().toString(), "fixture")
        val stdout = NativeExtractor(context).execute(
            nativeDownloadOptions(job, root) + listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath))
        val selected = JSONObject(File(root, "video.info.json").readText())
        assertEquals("vp9+aud-opus", selected.getString("format_id"))
        val output = resolveDownloadedMediaFile(root, job)
        assertEquals("video.webm", output.name)
        verifyNativeOutput(output, false, 10_000_000, selected, stdout)
        MediaMetadataRetriever().use { media ->
            media.setDataSource(output.absolutePath)
            assertEquals("yes", media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            assertEquals("480", media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            requireNotNull(media.getFrameAtTime(0)).recycle()
        }
        val uri = Uri.parse(runBlocking { GalleryPublisher(context).publish(job, DownloadedVideo(output, "WebM fixture")) })
        try {
            assertEquals("video/webm", context.contentResolver.getType(uri))
        } finally { context.contentResolver.delete(uri, null, null) }
    }

    @Test fun formatChoiceComparesResolutionThenContainerThenCodec() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        fun youtube(vararg extra: JSONObject) = listOf(
            format("aud-aac", "a.m4a", audio = "mp4a.40.2"), format("aud-opus", "a.webm", audio = "opus"),
            format("h264-1080", "v.mp4", null, 1920, 1080, "avc1.640028"),
            format("vp9-1080", "v.webm", null, 1920, 1080, "vp9"),
            format("av1-1080", "v.mp4", null, 1920, 1080, "av01.0.08M.08"),
        ) + extra
        val vp9 = format("vp9-2160", "v.webm", null, 3840, 2160, "vp9")
        val av1Webm = format("av1-2160", "v.webm", null, 3840, 2160, "av01.0.12M.08")
        val av1Mp4 = format("av1-2160", "v.mp4", null, 3840, 2160, "av01.0.12M.08")
        val portrait = format("vp9-portrait", "v.webm", null, 2160, 3840, "vp9")
        val cases = listOf(
            Triple(youtube(vp9), 0, "vp9-2160+aud-opus webm"),
            Triple(youtube(vp9), 2160, "vp9-2160+aud-opus webm"),
            Triple(youtube(vp9), 1080, "h264-1080+aud-aac mp4"),
            Triple(youtube(av1Webm), 0, "av1-2160+aud-opus webm"),
            Triple(youtube(vp9, av1Mp4), 2160, "av1-2160+aud-aac mp4"),
            Triple(youtube(portrait), 2160, "vp9-portrait+aud-opus webm"),
            Triple(youtube(), 2160, "h264-1080+aud-aac mp4"),
            Triple(listOf(format("h265", "v.mp4", null, 1080, 1920, "h265", "aac"), format("h264", "v.mp4", null, 1080, 1920, "h264", "aac")), 0, "h264 mp4"),
        )
        for ((formats, height, expected) in cases) {
            val metadata = File(root, "source.json").apply { writeText(post("fixture", formats).toString()) }
            val chosen = extractor.execute(nativeDownloadOptions(DownloadJob("fixture", "fixture", qualityHeight = height), root) +
                listOf("--simulate", "--print", "%(format_id)s %(ext)s", "--load-info-json", metadata.absolutePath))
            assertEquals("$expected at $height", expected, chosen.trim())
        }
    }

    @Test fun nativeCarouselSavesEveryItemInOrderAndReportsAFailedOne() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        val job = DownloadJob("fixture", "https://www.instagram.com/p/Fixture/")
        val late = File(root, "late.mp4")
        fun video(id: String, file: String) =
            post(id, listOf(format("0", file, root, 320, 240, "avc1", "aac"))).put("duration", 2.0)
        fun photo(id: String) = post(id, emptyList()).put("thumbnails", JSONArray()
            .put(JSONObject().put("url", "https://scontent.cdninstagram.com/v/$id.jpg").put("width", 1080).put("height", 1350)))
        val playlist = post("Fixture", emptyList()).put("_type", "playlist").put("entries", JSONArray()
            .put(photo("one")).put(video("two", "sample-av.mp4")).put(video("three", late.name)).put(photo("four")))
        val metadata = File(root, "source.json").apply { writeText(playlist.toString()) }
        fun download(): DownloadedVideo {
            clearPreviousNativeOutput(root)
            val failure = assertThrows("Photos always end the native run with an error", NativeExtractorException::class.java) {
                extractor.execute(nativeDownloadOptions(job, root) +
                    listOf("--enable-file-urls", "--no-clean-info-json", "--load-info-json", metadata.absolutePath))
            }
            return collectCarousel(requireNotNull(readCarousel(root)), failure.stdout, failure.message.orEmpty(),
                savePhoto = { File(root, "photo-${it.number}.jpg") },
                verifyVideo = { file, details -> verifyNativeOutput(file, false, 10_000_000, details, "") })
        }
        fun DownloadedVideo.files() = (listOf(this) + extraOutputs).map { it.file.name }

        val partial = download()
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "photo-4.jpg"), partial.files())
        val incomplete = requireNotNull(partial.incomplete)
        assertTrue(incomplete.message, incomplete.message.startsWith("3 of 4 items were saved. Missing: item 3. "))

        File(root, "sample-av.mp4").copyTo(late)
        val complete = download()
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "video-003.mp4", "photo-4.jpg"), complete.files())
        assertNull(complete.incomplete)
    }

    private fun post(id: String, formats: List<JSONObject>) = JSONObject().put("id", id).put("title", "Fixture post")
        .put("extractor", "generic").put("extractor_key", "Generic").put("formats", JSONArray(formats))

    /** Without a [root] the format only takes part in the choice and is never downloaded. */
    private fun format(id: String, file: String, root: File? = null, width: Int = 0, height: Int = 0,
                       video: String = "none", audio: String = "none") = JSONObject()
        .put("format_id", id).put("ext", file.substringAfterLast('.')).put("vcodec", video).put("acodec", audio)
        .put("url", root?.let { File(it, file).toURI().toString() } ?: "https://media.invalid/$file")
        .apply { if (height > 0) put("width", width).put("height", height) }

    @Test fun exportAudioAndTrimPreserveOriginal() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation(); val context = instrument.targetContext
        val input = File(context.cacheDir,"edit-source.mp4")
        instrument.context.assets.open("sample-av.mp4").use { stream -> input.outputStream().use { stream.copyTo(it) } }
        val original = input.readBytes()
        val clipped = File(context.cacheDir,"clipped-test.mp4")
        try {
            MediaTools.export(context, Uri.fromFile(input), clipped, 0, 1000, false)
            MediaMetadataRetriever().use { media -> media.setDataSource(clipped.absolutePath)
                val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                assertTrue(duration in 1..1500)
            }
            val audio = File(context.cacheDir,"audio-export-test.m4a")
            try {
                MediaTools.export(context, Uri.fromFile(input), audio, 0, null, true)
                MediaMetadataRetriever().use { media -> media.setDataSource(audio.absolutePath)
                    assertEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    assertNotEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                }
            } finally { audio.delete() }
            assertArrayEquals(original, input.readBytes())
        } finally { input.delete(); clipped.delete() }
    }

    @Test fun nativeValidationRequiresDurationAndTheRequestedStreamType() = withVerificationFixtures { root ->
        val video = File(root, "video-only.mp4")
        val audio = File(root, "audio-only.m4a")
        val combined = File(root, "sample-av.mp4")
        fun verify(file: File, audioOnly: Boolean) = verifyNativeOutput(file, audioOnly, 10_000_000, null, "")

        verify(video, audioOnly = false)
        verify(combined, audioOnly = false)
        verify(audio, audioOnly = true)

        assertThrows(MediaVerificationException::class.java) { verify(audio, audioOnly = false) }
        val unexpectedVideo = assertThrows(IOException::class.java) { verify(combined, audioOnly = true) }
        assertTrue(unexpectedVideo.message.orEmpty().contains("Audio verification"))
        val noAudio = assertThrows(IOException::class.java) { verify(video, audioOnly = true) }
        assertTrue(noAudio.message.orEmpty().contains("Audio verification"))
        assertThrows(MediaVerificationException::class.java) { verify(File(root, "empty.mp4").apply { createNewFile() }, audioOnly = false) }
        assertThrows(MediaVerificationException::class.java) { verify(File(root, "corrupt.mp4").apply { writeBytes(ByteArray(2048)) }, audioOnly = false) }
    }

    @Test fun nativeValidationPreservesAudioAdvertisedBySelectedOrAvailableFormats() = withVerificationFixtures { root ->
        val silent = File(root, "video-only.mp4")
        val audioCodec = JSONObject().put("acodec", "aac")
        val metadataVariants = listOf(
            audioCodec,
            JSONObject().put("requested_formats", JSONArray().put(audioCodec)),
            JSONObject().put("requested_downloads", JSONArray().put(JSONObject().put("requested_formats", JSONArray().put(audioCodec)))),
            JSONObject().put("acodec", "none").put("formats", JSONArray().put(JSONObject.NULL).put(audioCodec)),
        )

        for (metadata in metadataVariants) {
            val failure = assertThrows(IOException::class.java) {
                verifyNativeOutput(silent, audioOnly = false, maxBytes = 10_000_000, metadata = metadata, extractorOutput = "")
            }
            assertTrue(failure.message.orEmpty().contains("Audio verification"))
        }
        val silentMetadata = JSONObject().put("acodec", "none").put("formats", JSONArray().put(JSONObject().put("acodec", JSONObject.NULL)))
        verifyNativeOutput(silent, audioOnly = false, maxBytes = 10_000_000, metadata = silentMetadata, extractorOutput = "")
    }

    @Test fun retryClearsOldCompleteOutputsAndStillKeepsResumableParts() = withVerificationFixtures { root ->
        listOf("video.mp4", "video.m4a", "video.webm").forEach { name ->
            File(root, "sample-av.mp4").copyTo(File(root, name))
        }
        File(root, "video.info.json").writeText("{}")
        val parts = listOf("video.mp4.part", "video.mp4.ytdl", "video.f137.mp4", "video.f137.mp4.part-Frag1")
        parts.forEach { name -> File(root, name).writeText("partial") }
        val output = File(root, "video.mp4")
        val skip = assertThrows(IllegalStateException::class.java) {
            verifyNativeOutput(output, audioOnly = false, maxBytes = 10_000_000, metadata = null,
                extractorOutput = "[download] File is larger than max-filesize")
        }
        assertEquals("Video exceeds the selected file size limit", skip.message)

        clearPreviousNativeOutput(root)

        listOf("video.mp4", "video.m4a", "video.webm", "video.info.json").forEach { assertFalse(File(root, it).exists()) }
        parts.forEach { assertEquals("partial", File(root, it).readText()) }
    }

    private fun withVerificationFixtures(block: (File) -> Unit) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val root = File(instrument.targetContext.cacheDir, "verify-output-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            listOf("video-only.mp4", "audio-only.m4a", "sample-av.mp4", "video-only-vp9.webm", "audio-only-opus.webm").forEach { name ->
                instrument.context.assets.open(name).use { input -> File(root, name).outputStream().use { input.copyTo(it) } }
            }
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
