package app.snaptok.download

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.snaptok.core.VideoQuality
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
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
            YoutubeDL.init(context); FFmpeg.init(context)
            val info = JSONObject().put("id", "fixture").put("title", "Merge fixture").put("extractor", "generic").put("extractor_key", "Generic")
                .put("formats", JSONArray().put(JSONObject().put("format_id", "video").put("url", File(root,"video-only.mp4").toURI().toString()).put("ext", "mp4").put("vcodec", "avc1").put("acodec", "none").put("width",320).put("height",240))
                    .put(JSONObject().put("format_id", "audio").put("url",File(root,"audio-only.m4a").toURI().toString()).put("ext","m4a").put("vcodec","none").put("acodec","aac")))
            val metadata = File(root, "info.json").apply { writeText(info.toString()) }
            val output = File(root,"merged.mp4")
            val request = YoutubeDLRequest(emptyList<String>()).addOption("--load-info-json",metadata.absolutePath).addOption("--enable-file-urls")
                .addOption("-f",VideoQuality.selector()).addOption("--merge-output-format","mp4").addOption("-o",output.absolutePath)
            val response = YoutubeDL.execute(request, "merge-fixture", null)
            verifyNativeOutput(output, audioOnly = false, maxBytes = 10_000_000, metadata = info, extractorOutput = response.out)
            MediaMetadataRetriever().use { media -> media.setDataSource(output.absolutePath)
                assertEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes",media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            }
        } finally { root.deleteRecursively() }
    }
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
            listOf("video-only.mp4", "audio-only.m4a", "sample-av.mp4").forEach { name ->
                instrument.context.assets.open(name).use { input -> File(root, name).outputStream().use { input.copyTo(it) } }
            }
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
