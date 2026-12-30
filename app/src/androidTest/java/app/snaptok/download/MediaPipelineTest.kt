package app.snaptok.download

import android.graphics.Bitmap
import android.graphics.Color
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

    @Test fun directWebmUsesTheActualTracksWhenTheHostLabelsItAudioOnly() = withVerificationFixtures { root ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val extractor = NativeExtractor(context)
        fun download(file: String, container: String = "auto") {
            val job = DownloadJob("fixture", "fixture", container = container, qualityHeight = 720, embedMetadata = false)
            clearPreviousNativeOutput(root)
            val stream = format("webm", file, root).apply { remove("acodec") }
            val info = post("fixture", listOf(stream)).put("direct", true)
            val metadata = File(root, "source.json").apply { writeText(info.toString()) }
            val output = extractor.execute(nativeDownloadOptions(job, root) +
                listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath))
            val selected = JSONObject(File(root, "video.info.json").readText())
            verifyNativeOutput(resolveDownloadedMediaFile(root, job), false, 10_000_000, selected, output, job.container)
        }
        download("video-only-vp9.webm")
        assertArrayEquals(File(root, "video-only-vp9.webm").readBytes(), File(root, "video.webm").readBytes())
        download("video-only-vp9.webm", "mp4")
        assertTrue(File(root, "video.mp4").length() > 0)
        val audio = assertThrows(AudioOnlySourceException::class.java) { download("audio-only-opus.webm") }
        assertFalse(app.snaptok.core.FailurePolicy.classify(audio).retryable)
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
        val job = DownloadJob(UUID.randomUUID().toString(), "fixture", container = "auto")
        val stdout = NativeExtractor(context).execute(
            nativeDownloadOptions(job, root) + listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath))
        val selected = JSONObject(File(root, "video.info.json").readText())
        assertEquals("vp9+aud-opus", selected.getString("format_id"))
        val output = resolveDownloadedMediaFile(root, job)
        assertEquals("video.webm", output.name)
        verifyNativeOutput(output, false, 10_000_000, selected, stdout, job.container)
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

    @Test fun originalAudioIsCopiedOutOfItsSourceAndSilentSourcesAreRefused() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        val job = DownloadJob("fixture", "fixture", audioOnly = true, audioFormat = "original")
        val samples = 8_000
        val pcm = ByteArray(samples * 2) { (it * 37 % 40).toByte() }
        File(root, "sound.wav").writeBytes(java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(samples).putInt(samples * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2).put(pcm).array())
        ffmpeg("-i", "$root/video-only.mp4", "-i", "$root/sound.wav", "-map", "0:v", "-map", "1:a", "-c", "copy", "$root/pcm.mov")
        fun attempt(source: JSONObject, details: MutableList<TransferDetails> = mutableListOf()): String {
            clearPreviousNativeOutput(root)
            val metadata = File(root, "source.json").apply { writeText(post("fixture", listOf(source)).toString()) }
            return extractor.execute(nativeDownloadOptions(job, root) + listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath),
                root) { details += it }
        }
        for ((source, expected) in listOf(
            format("av", "sample-av.mp4", root, 320, 240, "avc1", "aac") to "video.m4a",
            format("opus", "audio-only-opus.webm", root, audio = "opus") to "video.webm",
            format("wav", "sound.wav", root, audio = "pcm_s16le") to "video.wav",
            format("mov", "pcm.mov", root, 320, 240, "avc1", "sowt") to "video.wav",
        )) {
            val details = mutableListOf<TransferDetails>()
            val stdout = attempt(source, details)
            val sound = extractor.sound(resolveDownloadedMediaFile(root, job))
            assertEquals(expected, sound.file.name)
            verifyNativeOutput(sound.file, true, 10_000_000, null, stdout, hasCover = sound.hasCover)
            if (expected == "video.wav") assertArrayEquals("Every sample is kept", pcm, sound.file.readBytes().takeLast(pcm.size).toByteArray())
            assertEquals(100, details.last { it.phase == TransferPhase.DOWNLOADING }.percent)
            assertEquals(TransferPhase.PROCESSING, details.last().phase)
            assertFalse("Progress stays out of the output", "SNAPTOK-" in stdout)
        }
        val declared = assertThrows(NativeExtractorException::class.java) { attempt(format("silent", "video-only.mp4", root, 320, 240, "avc1")) }
        assertNotNull(declared.message, audioSourceFailure(job, declared.message))
        attempt(format("silent", "video-only.mp4", root, 320, 240).apply { remove("vcodec"); remove("acodec") })
        val found = assertThrows(IOException::class.java) { extractor.sound(resolveDownloadedMediaFile(root, job)) }
        assertTrue(found.message, "no audio" in found.message.orEmpty())
    }

    @Test fun aMovingPictureIsRemovedFromAnAudioFileAndACoverIsKept() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        fun jpeg(color: Int) = java.io.ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color); compress(Bitmap.CompressFormat.JPEG, 90, out); recycle() }
        }.toByteArray()
        File(root, "cover.mjpeg").writeBytes(jpeg(Color.RED))
        File(root, "moving.mjpeg").writeBytes(listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE).map { jpeg(it) }.reduce { all, next -> all + next })
        for ((name, options) in listOf("moving" to emptyList<String>(), "cover" to listOf("-disposition:v:0", "attached_pic"))) {
            val source = File(root, "$name.m4a")
            ffmpeg("-f", "mjpeg", "-i", "$root/$name.mjpeg", "-i", "$root/audio-only.m4a", "-map", "0:v", "-map", "1:a", "-c", "copy",
                *options.toTypedArray(), "-f", "mp4", source.path)
            val before = source.readBytes()
            val sound = extractor.sound(source)
            assertEquals(source.name, sound.file.name)
            assertEquals(name, name == "cover", sound.hasCover)
            assertEquals("A file with only a cover is not changed", name == "cover", before.contentEquals(sound.file.readBytes()))
            verifyNativeOutput(sound.file, true, 10_000_000, null, "", hasCover = sound.hasCover)
        }
    }

    private fun ffmpeg(vararg arguments: String) {
        val program = File(InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val process = ProcessBuilder(listOf(program.absolutePath, "-nostdin", "-v", "error", "-y") + arguments).redirectErrorStream(true).start()
        val log = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(log, 0, process.waitFor())
    }

    @Test fun mp4ChoiceAlwaysProducesARealMp4() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        val h264 = format("h264", "video-only.mp4", root, 320, 240, "avc1.42001E")
        val aac = format("aud-aac", "audio-only.m4a", root, audio = "mp4a.40.2")
        val web = listOf(format("vp9", "video-only-vp9.webm", root, 640, 480, "vp9"), format("aud-opus", "audio-only-opus.webm", root, audio = "opus"))
        val vorbis = format("aud-vorbis", "audio-only-vorbis.webm", root, audio = "vorbis")
        // FFmpeg cannot put these into an MP4. They are not even downloaded.
        val vp8 = format("vp8", "v.webm", null, 1280, 720, "vp8")
        val ac4 = format("aud-ac4", "a.m4a", audio = "ac-4.02.01.03")
        val aboveLimit = format("h264", "video-only.mp4", root, 1920, 1080, "avc1.42001E")
        for ((formats, height, expected) in listOf(
            Triple(web + h264 + aac, 0, "h264+aud-aac"),
            // The next sources have nothing that belongs in MP4, so their streams are copied into one.
            Triple(web, 0, "vp9+aud-opus"),
            Triple(listOf(web.first(), vorbis), 0, "vp9+aud-vorbis"),
            Triple(listOf(vp8, aboveLimit, ac4, aac), 720, "h264+aud-aac"),
        )) {
            clearPreviousNativeOutput(root)
            val metadata = File(root, "source.json").apply { writeText(post("fixture", formats).toString()) }
            val job = DownloadJob("fixture", "fixture", qualityHeight = height)
            val stdout = extractor.execute(nativeDownloadOptions(job, root) + listOf("--enable-file-urls", "--load-info-json", metadata.absolutePath))
            val selected = JSONObject(File(root, "video.info.json").readText())
            assertEquals(expected, selected.getString("format_id"))
            val output = resolveDownloadedMediaFile(root, job)
            assertEquals("video.mp4", output.name)
            verifyNativeOutput(output, false, 10_000_000, selected, stdout, job.container)
        }
    }

    @Test fun formatChoiceComparesResolutionBeforeContainerAndCodec() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        val sounds = listOf(format("aud-aac", "a.m4a", audio = "mp4a.40.2"), format("aud-opus", "a.webm", audio = "opus"))
        val hd = sounds + listOf(
            format("h264-1080", "v.mp4", null, 1920, 1080, "avc1.640028"),
            format("vp9-1080", "v.webm", null, 1920, 1080, "vp9"),
            format("av1-1080", "v.mp4", null, 1920, 1080, "av01.0.08M.08"),
        )
        val vp9 = format("vp9-2160", "v.webm", null, 3840, 2160, "vp9")
        val av1Webm = format("av1-2160", "v.webm", null, 3840, 2160, "av01.0.12M.08")
        val av1Mp4 = format("av1-2160", "v.mp4", null, 3840, 2160, "av01.0.12M.08")
        val nearHd = listOf(format("h264-1080", "v.mp4", null, 1920, 1080, "avc1"), format("vp9-1120", "v.webm", null, 1992, 1120, "vp9"))
        val shapes = listOf(format("land-600", "v.mp4", null, 1066, 600, "avc1"), format("portrait-720", "v.mp4", null, 720, 1280, "avc1"))
        val large = listOf(format("h264-2160", "v.mp4", null, 3840, 2160, "avc1"), format("h264-1440", "v.mp4", null, 2560, 1440, "avc1"))
        val silent = format("silent", "v.mp4", null, 1920, 1080, "avc1")
        fun JSONObject.preferred(by: Int) = put("preference", by)
        fun full(height: Int) = format("full-$height", "v.mp4", null, height * 16 / 9, height, "avc1", "aac")
        fun picture(height: Int) = format("h264-$height", "v.mp4", null, height * 16 / 9, height, "avc1")
        fun vp9(height: Int) = format("vp9-$height", "v.webm", null, height * 16 / 9, height, "vp9")
        fun vp8(height: Int) = format("vp8-$height", "v.webm", null, height * 16 / 9, height, "vp8")
        val unknown = format("unknown-720", "v.webm", null, 1280, 720).apply { remove("vcodec") }
        val speex = format("aud-speex", "a.ogg", audio = "speex")
        class Case(val formats: List<JSONObject>, val height: Int, val auto: String?, val mp4: String? = auto) {
            fun expected(container: String) = if (container == "auto") auto else mp4
        }
        val cases = listOf(
            Case(hd, 2160, "h264-1080+aud-aac mp4"),
            Case(hd + vp9, 0, "vp9-2160+aud-opus webm", "h264-1080+aud-aac mp4"),
            Case(hd + vp9, 2160, "vp9-2160+aud-opus webm", "h264-1080+aud-aac mp4"),
            Case(hd + vp9, 1080, "h264-1080+aud-aac mp4"),
            Case(hd + vp9 + av1Mp4, 2160, "av1-2160+aud-aac mp4"),
            // AV1 belongs in MP4 too, whichever file it comes from.
            Case(hd + av1Webm, 0, "av1-2160+aud-opus webm", "av1-2160+aud-aac mp4"),
            Case(sounds + nearHd, 0, "vp9-1120+aud-opus webm", "h264-1080+aud-aac mp4"),
            Case(sounds + nearHd, 1080, "h264-1080+aud-aac mp4"),
            // The limit comes before the container. VP9 goes into MP4 only when nothing else fits within the limit.
            Case(sounds + picture(1080) + format("vp9-720", "v.webm", null, 1280, 720, "vp9"), 720, "vp9-720+aud-opus webm", "vp9-720+aud-aac mp4"),
            Case(sounds + picture(1080) + picture(480) + format("vp9-720", "v.webm", null, 1280, 720, "vp9"), 720,
                "vp9-720+aud-opus webm", "h264-480+aud-aac mp4"),
            // FFmpeg cannot put VP8 into MP4, so it never replaces what can go there. WebM video of an unknown codec may be VP8.
            Case(sounds + vp8(720) + picture(1080), 720, "vp8-720+aud-opus webm", "h264-1080+aud-aac mp4"),
            Case(sounds + vp8(720) + vp9(480) + picture(1080), 720, "vp8-720+aud-opus webm", "vp9-480+aud-aac mp4"),
            Case(sounds + vp8(1080) + vp9(720), 0, "vp8-1080+aud-opus webm", "vp9-720+aud-aac mp4"),
            Case(sounds + unknown + picture(1080), 720, "unknown-720+aud-opus webm", "h264-1080+aud-aac mp4"),
            // Nothing fits, so the smallest size above the limit comes before the codec.
            Case(sounds + vp9(1080) + picture(2160), 720, "vp9-1080+aud-opus webm", "vp9-1080+aud-aac mp4"),
            Case(sounds + vp9(1080) + picture(1080) + picture(2160), 720, "h264-1080+aud-aac mp4"),
            Case(sounds + vp8(1080) + picture(2160), 720, "vp8-1080+aud-opus webm", "h264-2160+aud-aac mp4"),
            // Sound that FFmpeg cannot put into MP4 is not picked either. This is a rule of the MP4 choice only.
            Case(listOf(sounds.last(), speex, picture(1080)), 0, null, "h264-1080+aud-opus mp4"),
            Case(listOf(speex, picture(1080), full(480)), 0, null, "full-480 mp4"),
            Case(sounds + shapes, 720, "portrait-720+aud-aac mp4"),
            Case(sounds + large, 720, "h264-1440+aud-aac mp4"),
            Case(sounds + format("ultrawide", "v.webm", null, 2560, 1066, "vp9") + format("wide", "v.mp4", null, 1920, 800, "avc1"), 1080,
                "ultrawide+aud-opus webm", "wide+aud-aac mp4"),
            Case(sounds + format("square", "v.webm", null, 1440, 1440, "vp9") + format("small", "v.mp4", null, 1080, 1080, "avc1"), 1440,
                "square+aud-opus webm", "small+aud-aac mp4"),
            Case(listOf(format("h265", "v.mp4", null, 1080, 1920, "h265", "aac"), format("h264", "v.mp4", null, 1080, 1920, "h264", "aac")), 0, "h264 mp4"),
            Case(listOf(silent, format("sound", "v.mp4", null, 854, 480, "avc1", "aac")), 0, "sound mp4"),
            Case(listOf(silent), 720, "silent mp4"),
            // The source likes the smaller video better. That must not decide the resolution.
            Case(listOf(full(720).preferred(10), full(1080)), 1080, "full-1080 mp4"),
            Case(sounds + picture(720).preferred(5) + picture(1080), 1080, "h264-1080+aud-aac mp4"),
            // A value below the default marks a watermarked or damaged format, which stays the last resort.
            Case(listOf(full(720), full(1080).preferred(-2)), 0, "full-720 mp4"),
            Case(listOf(full(720).preferred(-1), full(1080).preferred(-10)), 1080, "full-720 mp4"),
            Case(sounds + picture(1080).preferred(-2) + format("vp9-1080", "v.webm", null, 1920, 1080, "vp9"), 0,
                "vp9-1080+aud-opus webm", "vp9-1080+aud-aac mp4"),
            Case(listOf(full(1080).preferred(-10), full(720).preferred(-100)), 0, "full-1080 mp4"),
        )
        // One engine start per container and height keeps this quick on the emulator.
        for (container in listOf("auto", "mp4")) for ((height, group) in cases.filter { it.expected(container) != null }.groupBy { it.height }) {
            val entries = JSONArray(group.mapIndexed { index, case -> post("case$index", case.formats) })
            val metadata = File(root, "source.json").apply {
                writeText(post("cases", emptyList()).put("_type", "playlist").put("entries", entries).toString())
            }
            val options = nativeDownloadOptions(DownloadJob("fixture", "https://www.instagram.com/p/Fixture/", qualityHeight = height, container = container), root)
            val chosen = extractor.execute(options + listOf("--simulate", "--print", "%(format_id)s %(ext)s",
                "--no-clean-info-json", "--load-info-json", metadata.absolutePath)).trim().lines()
            assertEquals("$container at $height", group.map { it.expected(container) }, chosen)
        }
    }

    /** Runs the real Instagram plugin on synthetic post data, without the network. */
    @Test fun nativeCarouselSavesEveryItemInOrderAndReportsWhatIsMissing() = withVerificationFixtures { root ->
        val instrument = InstrumentationRegistry.getInstrumentation()
        val extractor = NativeExtractor(instrument.targetContext)
        val plugin = File(root, "plugins/fixture/yt_dlp_plugins/extractor/post_fixture.py").apply { check(parentFile!!.mkdirs()) }
        instrument.context.assets.open("post_fixture.py").use { input -> plugin.outputStream().use { input.copyTo(it) } }
        val job = DownloadJob("fixture", "https://www.instagram.com/p/Fixture/")
        val source = File(root, "post.json")
        fun media(id: Int, type: Int?, video: String? = null) = JSONObject().put("pk", "$id")
            .put("image_versions2", JSONObject().put("candidates", JSONArray().put(JSONObject()
                .put("url", "https://scontent.cdninstagram.com/v/$id.jpg").put("width", 1080).put("height", 1350))))
            .apply {
                type?.let { put("media_type", it) }
                video?.let { put("video_versions", JSONArray().put(JSONObject().put("url", "https://media.invalid/$it").put("width", 320).put("height", 240))) }
            }
        fun download(vararg children: Any, limit: Long = 10_000_000, count: Any? = children.size): DownloadedVideo {
            clearPreviousNativeOutput(root)
            source.writeText(JSONObject().put("pk", "99").put("media_type", 8).put("user", JSONObject().put("username", "fixture"))
                .put("carousel_media", JSONArray(children.toList())).putOpt("carousel_media_count", count).toString())
            var errors = ""
            val stdout = try {
                extractor.execute(nativeDownloadOptions(job, root) + listOf("--max-filesize", "$limit", "--enable-file-urls",
                    "--plugin-dirs", File(root, "plugins").absolutePath, "--", "snaptokfixture:${source.absolutePath}"))
            } catch (failure: NativeExtractorException) {
                errors = failure.message.orEmpty()
                failure.stdout
            }
            return collectCarousel(readCarousel(root) ?: throw IOException(errors), stdout, errors, limit,
                savePhoto = { item, _ -> File(root, "photo-${item.number}.jpg") },
                verifyVideo = { file, details -> verifyNativeOutput(file, false, limit, details, "", job.container) })
        }
        /** Staged videos are named after the id of their item too. */
        fun DownloadedVideo.files() = (listOf(this) + extraOutputs).map { it.file.name.replace(Regex("=[^.]+"), "") }
        val photo = media(1, 1)
        val video = media(2, 2, "sample-av.mp4")

        val complete = download(photo, video, media(3, 2, "sample-av.mp4"), media(4, 1))
        assertEquals(listOf("photo-1.jpg", "video-002.mp4", "video-003.mp4", "photo-4.jpg"), complete.files())
        assertNull(complete.incomplete)

        // yt-dlp drops the empty child and would number the video 2 of 2.
        val gap = download(photo, JSONObject.NULL, video)
        assertEquals(listOf("photo-1.jpg", "video-003.mp4"), gap.files())
        assertEquals("2 of 3 items were saved. Missing: item 2. Instagram did not provide this item.", gap.incomplete?.message)

        val withheld = download(video, media(3, 2), media(4, null), count = 4)
        assertEquals(listOf("video-001.mp4"), withheld.files())
        assertTrue(withheld.incomplete!!.message, withheld.incomplete!!.message.startsWith("1 of 4 items were saved. Missing: items 2, 3, 4. "))

        val failed = download(video, media(3, 2, "not-there.mp4"), photo)
        assertEquals(listOf("video-001.mp4", "photo-3.jpg"), failed.files())
        assertTrue(failed.incomplete!!.message, failed.incomplete!!.message.startsWith("2 of 3 items were saved. Missing: item 2. "))

        // Instagram may write the number as text. Two returned items do not make a complete post of three.
        val shortened = download(video, media(3, 2, "sample-av.mp4"), count = "3")
        assertEquals(listOf("video-001.mp4", "video-002.mp4"), shortened.files())
        assertEquals("2 of 3 items were saved. Missing: item 3. Instagram did not provide this item.", shortened.incomplete?.message)
        for (unusable in listOf(null, "many", "999999999999", 1)) {
            val unknown = download(video, media(3, 2, "sample-av.mp4"), count = unusable)
            assertEquals("$unusable", listOf("video-001.mp4", "video-002.mp4"), unknown.files())
            assertTrue("$unusable", unknown.incomplete!!.message.startsWith("2 items were saved. Instagram did not say how many items"))
        }
        // This sentence sends the post to the photo embed.
        val empty = assertThrows(IOException::class.java) { download(count = "3") }
        assertTrue(empty.message, "Instagram did not return the items of this post (3 expected)" in empty.message.orEmpty())
        val uncounted = assertThrows(IOException::class.java) { download(count = null) }
        assertTrue(uncounted.message, "Instagram did not return the items of this post" in uncounted.message.orEmpty())
        assertFalse(uncounted.message, "expected)" in uncounted.message.orEmpty())

        // Each video fits the limit, but not both together.
        val limited = download(video, media(3, 2, "sample-av.mp4"), limit = File(root, "sample-av.mp4").length() * 3 / 2)
        assertEquals(listOf("video-001.mp4"), limited.files())
        assertTrue(limited.incomplete!!.message, "Missing: item 2. The media exceeds your file size limit." in limited.incomplete!!.message)

        val photos = assertThrows(PhotoOnlyPostException::class.java) { download(photo, media(4, 1)) }
        assertEquals(2, photos.post?.images?.size)
        assertNull(assertThrows(PhotoOnlyPostException::class.java) { download(photo, JSONObject.NULL) }.post)
    }

    /** Runs the real X plugin on synthetic posts, without the network. */
    @Test fun nativeXPostNeverSavesMediaFromAnotherSite() = withVerificationFixtures { root ->
        val instrument = InstrumentationRegistry.getInstrumentation()
        val extractor = NativeExtractor(instrument.targetContext)
        val plugin = File(root, "plugins/fixture/yt_dlp_plugins/extractor/x_fixture.py").apply { check(parentFile!!.mkdirs()) }
        instrument.context.assets.open("x_fixture.py").use { input -> plugin.outputStream().use { input.copyTo(it) } }
        fun media(type: String) = JSONObject().put("type", type).put("id_str", "7$type").apply {
            if (type == "video") put("video_info", JSONObject().put("variants", JSONArray().put(JSONObject()
                .put("url", File(root, "sample-av.mp4").toURI().toString()).put("bitrate", 1000))))
        }
        fun status(link: String? = null, card: JSONObject? = null, vararg media: JSONObject) = JSONObject().put("full_text", "Fixture")
            .put("extended_entities", JSONObject().put("media", JSONArray(media.toList())))
            .put("entities", JSONObject().put("urls", JSONArray().apply { link?.let { put(JSONObject().put("expanded_url", it)) } }))
            .putOpt("card", card)
        val player = JSONObject().put("name", "player").put("binding_values", JSONObject().put("player_url",
            JSONObject().put("type", "STRING").put("string_value", "https://www.youtube.com/embed/F9C3tc-ws7M")))
        val shortLink = JSONObject().put("name", "summary").put("binding_values", JSONObject().put("card_url",
            JSONObject().put("type", "STRING").put("string_value", "https://t.co/fixture")))
        val outside = "https://www.youtube.com/watch?v=F9C3tc-ws7M"
        // The fixture lets every page that is not a post lead to a video on another site, as a redirect would.
        val photos = listOf(status(outside, null, media("photo"), media("photo")), status(card = player), status("https://x.com.example.org/i/status/1000001"), status(),
            status("https://x.com/fixture", null, media("photo")), status("https://x.com/i/redirect?url=https%3A%2F%2Fexample.org%2Fvideo"), status(card = shortLink))
        val watchable = listOf(status(outside, null, media("video")), status(card = player, media = arrayOf(media("video"))),
            status("https://x.com/i/status/1000101"), status("https://twitter.com/i/broadcasts/1abc"), status("https://video.twimg.com/ext_tw_video/1/pu/vid/1.mp4"))
        val linksToPhotoPost = 1000201
        val posts = JSONObject().put("$linksToPhotoPost", status("https://x.com/i/status/1000001", null, media("photo")))
        val ownAlbum = 1000202
        val attachment = media("photo").put("expanded_url", "https://x.com/fixture/status/$ownAlbum/photo/1")
            .put("media_url_https", "https://pbs.twimg.com/media/own.jpg")
        posts.put("$ownAlbum", status("https://x.com/i/status/1000101", null, attachment).put("id_str", "$ownAlbum"))
        photos.forEachIndexed { index, post -> posts.put("${1000001 + index}", post) }
        watchable.forEachIndexed { index, post -> posts.put("${1000101 + index}", post) }
        File(plugin.parentFile, "status.json").writeText(posts.toString())
        val fixtures = listOf("--enable-file-urls", "--plugin-dirs", File(root, "plugins").absolutePath)
        fun job(id: Int) = DownloadJob("fixture", "https://x.com/i/status/$id")
        fun links(first: Int, posts: List<JSONObject>) = posts.indices.map { job(first + it).url }

        // The photo fallback reads this sentence. Checking the formats of a post must not follow the link either.
        for (options in listOf(nativeDownloadOptions(job(1000001), root), listOf("--dump-single-json", "--skip-download", "--no-playlist"))) {
            val error = assertThrows(NativeExtractorException::class.java) { extractor.execute(options + fixtures + listOf("--", job(1000001).url)) }
            assertEquals(error.message, PhotoSource.X, nativeAlbumFallback(job(1000001), error.message))
        }
        val linked = assertThrows(NativeExtractorException::class.java) {
            extractor.execute(nativeDownloadOptions(job(linksToPhotoPost), root) + fixtures + listOf("--", job(linksToPhotoPost).url))
        }.message
        assertTrue(linked, linked!!.contains("ERROR: [twitter] $linksToPhotoPost: No video could be found in this tweet"))
        assertEquals(PhotoSource.X, nativeAlbumFallback(job(linksToPhotoPost), linked))
        val albumError = assertThrows(NativeExtractorException::class.java) {
            extractor.execute(nativeDownloadOptions(job(ownAlbum), root) + fixtures + listOf("--", job(ownAlbum).url))
        }
        assertEquals(PhotoSource.X, nativeAlbumFallback(job(ownAlbum), albumError.message))
        val status = extractor.execute(fixtures + listOf("--dump-single-json", "--skip-download", "--ignore-no-formats-error",
            "--", "snaptokxphotos:$ownAlbum"))
        assertEquals("https://pbs.twimg.com/media/own.jpg?name=orig",
            XPhotoPost.nativeAlbum(status, "$ownAlbum")!!.images.single().first())
        val simulate = nativeDownloadOptions(job(1000001), root) + fixtures + listOf("--no-abort-on-error", "--simulate", "--print", "%(extractor)s %(id)s", "--")
        val refused = assertThrows(NativeExtractorException::class.java) { extractor.execute(simulate + links(1000001, photos)) }
        assertEquals("", refused.stdout.trim())
        assertEquals(photos.indices.map { "ERROR: [twitter] ${1000001 + it}: No video could be found in this tweet" },
            refused.message!!.lines().filter { it.startsWith("ERROR:") })
        assertEquals(listOf("twitter 7video", "twitter 7video", "twitter 7video", "twitter:broadcast 1abc", "generic file"),
            extractor.execute(simulate + links(1000101, watchable)).trim().lines())
        assertTrue(root.list()!!.none { it.startsWith("video.") })

        extractor.execute(nativeDownloadOptions(job(1000101), root) + fixtures + listOf("--", job(1000101).url))
        assertEquals("video.mp4", resolveDownloadedMediaFile(root, job(1000101)).also { assertTrue(it.isFile) }.name)
    }

    @Test fun interruptedDownloadIsResumedOnlyByTheSameItem() = withVerificationFixtures { root ->
        val extractor = NativeExtractor(InstrumentationRegistry.getInstrumentation().targetContext)
        val metadata = File(root, "source.json")
        val formats = listOf(format("v", "video-only.mp4", root, 320, 240, "avc1.42001E"), format("a", "audio-only.m4a", root, audio = "mp4a.40.2"))
        fun attempt(job: DownloadJob, item: String, inPost: Boolean): String {
            clearPreviousNativeOutput(root)
            val source = post(item, formats)
            metadata.writeText((if (inPost) post("post", emptyList()).put("_type", "playlist").put("entries", JSONArray().put(source)) else source).toString())
            // Keeping the separate streams leaves what an attempt leaves that was interrupted before it merged them.
            return extractor.execute(nativeDownloadOptions(job, root) + listOf("--keep-video", "--enable-file-urls",
                "--no-clean-info-json", "--load-info-json", metadata.absolutePath))
        }
        val resumed = "has already been downloaded"
        val whole = DownloadJob("fixture", "https://www.instagram.com/p/Fixture/")
        for ((job, name) in listOf(whole to "video-001", whole.copy(itemIndex = 1, audioOnly = true) to "video", whole.copy(url = "fixture") to "video")) {
            val extension = if (job.audioOnly) "m4a" else "mp4"
            assertFalse(name, resumed in attempt(job, "ItemA", inPost = true))
            assertTrue(name, File(root, "$name=ItemA.$extension").isFile)
            val other = attempt(job, "ItemB", inPost = true)
            assertFalse("Item B took over the streams of item A: $other", resumed in other)
            assertTrue(name, File(root, "$name=ItemB.$extension").isFile)
            if (!job.audioOnly) assertTrue("The same item resumes", resumed in attempt(job, "ItemB", inPost = true))
        }
        // These ids look the same once they are part of a file name.
        for ((first, second) in listOf("item.a" to "item_a", "x".repeat(70) to "x".repeat(80), "y".repeat(70) to "y".repeat(64))) {
            assertFalse(first, resumed in attempt(whole, first, inPost = true))
            assertFalse("$second took over the streams of $first", resumed in attempt(whole, second, inPost = true))
            assertTrue("The same item resumes", resumed in attempt(whole, first, inPost = true))
        }
        assertTrue("An id that needs no change keeps its name", root.list()!!.any { it.startsWith("video-001=item_a.") })
        val picked = whole.copy(url = "fixture")
        attempt(picked, "item.a", inPost = true)
        assertTrue(resolveDownloadedMediaFile(root, picked).name.matches(Regex("video=item_a=[0-9a-f]{8}\\.mp4")))
        val single = whole.copy(url = "fixture")
        assertFalse(resumed in attempt(single, "Single", inPost = false))
        assertTrue("A single video resumes", resumed in attempt(single, "Single", inPost = false))
        assertEquals("video.mp4", resolveDownloadedMediaFile(root, single).name)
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
            listOf("video-only.mp4", "audio-only.m4a", "sample-av.mp4", "video-only-vp9.webm", "audio-only-opus.webm",
                "audio-only-vorbis.webm").forEach { name ->
                instrument.context.assets.open(name).use { input -> File(root, name).outputStream().use { input.copyTo(it) } }
            }
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
