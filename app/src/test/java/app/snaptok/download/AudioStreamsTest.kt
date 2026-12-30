package app.snaptok.download

import android.app.Application
import app.snaptok.core.FailurePolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioStreamsTest {
    private val directory = File.createTempFile("sound-", "").apply { delete(); mkdirs() }
    private val copies = mutableListOf<String>()

    @After fun tearDown() { directory.deleteRecursively() }

    private fun stream(index: Int, type: String, codec: String, vararg marks: String) =
        """{"index":$index,"codec_type":"$type","codec_name":"$codec","disposition":{${marks.joinToString { "\"$it\":1" }}}}"""

    private fun probed(format: String, vararg streams: String) =
        MediaProbe.parse("""{"streams":[${streams.joinToString()}],"format":{"format_name":"$format"}}""")

    private fun file(name: String, header: String) =
        File(directory, name).apply { writeBytes((header + "x".repeat(200)).toByteArray(Charsets.ISO_8859_1)) }

    /** Stands in for FFmpeg: [copied] is what a second look finds in the copy. */
    private fun sound(source: File, found: MediaProbe, copied: MediaProbe? = null) = soundOf(
        source,
        probe = { if (it == source) found else requireNotNull(copied) },
        copy = { _, stream, target -> copies += "$stream ${target.name}"; target.writeText("copy") },
    )

    private fun names() = directory.list().orEmpty().sorted()

    @Test fun onlyAnAttachedPictureIsACover() {
        val aac = stream(1, "audio", "aac")
        val moving = probed(MP4, stream(0, "video", "mjpeg", "default"), aac)
        assertTrue("A video can be made of JPEG images", moving.hasVideo)
        assertFalse(moving.hasCover)
        val cover = probed(MP4, aac, stream(0, "video", "mjpeg", "attached_pic"))
        assertTrue(cover.hasCover)
        assertFalse(cover.hasVideo)
        assertTrue("Chapter pictures change over time", probed(MP4, stream(0, "video", "mjpeg", "attached_pic", "timed_thumbnails"), aac).hasVideo)
        val both = probed(MP4, stream(0, "video", "png", "attached_pic"), aac, stream(2, "video", "h264"))
        assertTrue(both.hasCover && both.hasVideo)
    }

    @Test fun audioFilesAreKeptAsTheyAre() {
        for ((name, header, media) in listOf(
            Triple("a.m4a", FTYP, probed(MP4, stream(0, "audio", "alac"))),
            Triple("b.webm", WEBM, probed("matroska,webm", stream(0, "audio", "opus"))),
            Triple("c.wav", WAV, probed("wav", stream(0, "audio", "pcm_s24le"))),
        )) {
            val source = file(name, header)
            val kept = sound(source, media)
            assertEquals(source, kept.file)
            assertFalse(kept.hasCover)
        }
        val cover = sound(file("d.m4a", FTYP), probed(MP4, stream(0, "audio", "aac"), stream(1, "video", "mjpeg", "attached_pic")))
        assertTrue(cover.hasCover)
        assertEquals("Nothing was copied", emptyList<String>(), copies)
    }

    @Test fun soundOfAVideoIsCopiedIntoAFileThatHoldsItsCodec() {
        for ((codec, extension) in listOf("pcm_s16le" to "wav", "pcm_f32le" to "wav", "aac" to "m4a", "opus" to "opus", "vorbis" to "ogg", "flac" to "flac", "mp3" to "mp3")) {
            copies.clear()
            val result = sound(file("video.mov", FTYP), probed(MP4, stream(0, "video", "h264"), stream(1, "audio", codec)), probed("any", stream(0, "audio", codec)))
            assertEquals("video.$extension", result.file.name)
            assertEquals(listOf("1 video.audio.$extension"), copies)
            assertEquals("The video is gone", listOf("video.$extension"), names())
            result.file.delete()
        }
        val arguments = copyAudioArguments(File("a.mov"), 3, File("a.wav"))
        assertEquals("0:3", arguments[arguments.indexOf("-map") + 1])
        assertEquals("copy", arguments[arguments.indexOf("-c") + 1])
    }

    @Test fun movingPicturesInAnAudioFileAreRemoved() {
        val source = file("video.m4a", FTYP)
        val result = sound(source, probed(MP4, stream(0, "video", "mjpeg"), stream(1, "audio", "aac")), probed(MP4, stream(0, "audio", "aac")))
        assertEquals("video.m4a", result.file.name)
        assertEquals("copy", source.readText())
        assertFalse(result.hasCover)
        assertEquals(listOf("video.m4a"), names())
    }

    @Test fun theDefaultSoundIsChosen() {
        sound(file("video.mp4", FTYP), probed(MP4, stream(0, "video", "h264"), stream(1, "audio", "opus"), stream(2, "audio", "aac", "default")),
            probed(MP4, stream(0, "audio", "aac")))
        assertEquals(listOf("2 video.audio.m4a"), copies)
    }

    @Test fun soundThatCannotBeKeptExactlyIsRefusedOnce() {
        for (codec in listOf("pcm_s16be", "pcm_alaw", "ac3", "dts", "alac")) {
            val source = file("video.mkv", WEBM)
            val error = assertThrows(IOException::class.java) { sound(source, probed("matroska,webm", stream(0, "video", "h264"), stream(1, "audio", codec))) }
            assertFalse(codec, FailurePolicy.classify(error).retryable)
        }
        val silent = assertThrows(IOException::class.java) { sound(file("video.mp4", FTYP), probed(MP4, stream(0, "video", "h264"))) }
        assertFalse(FailurePolicy.classify(silent).retryable)
        assertEquals("Nothing was converted", emptyList<String>(), copies)
    }

    @Test fun aCopyThatDiffersIsNeverUsed() {
        val source = file("video.mov", FTYP)
        val found = probed(MP4, stream(0, "video", "h264"), stream(1, "audio", "pcm_s16le"))
        for (copied in listOf(
            probed("wav", stream(0, "audio", "mp3")), probed("wav"),
            probed("wav", stream(0, "audio", "pcm_s16le"), stream(1, "video", "mjpeg")),
        )) {
            assertThrows(MediaVerificationException::class.java) { sound(source, found, copied) }
            assertEquals("Only the source is left", listOf("video.mov"), names())
        }
    }

    private companion object {
        const val MP4 = "mov,mp4,m4a,3gp,3g2,mj2"
        const val FTYP = "\u0000\u0000\u0000\u0020ftypisom"
        const val WEBM = "\u001A\u0045\u00DF\u00A3\u0001\u0000\u0042\u0082\u0084webm"
        const val WAV = "RIFF\u0024\u0000\u0000\u0000WAVEfmt "
    }
}
