package app.snaptok.download

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What ffprobe found in a staged file. */
internal class MediaProbe(
    val formats: List<String>,
    val audio: List<Audio>,
    /** A single embedded picture. Android can report it as video. */
    val hasCover: Boolean,
    /** Any other picture stream, whatever its codec: a video can be made of JPEG images too. */
    val hasVideo: Boolean,
) {
    class Audio(val index: Int, val codec: String, val isDefault: Boolean)

    companion object {
        val ARGUMENTS = listOf(
            "-v", "error", "-show_entries",
            "format=format_name:stream=index,codec_type,codec_name:stream_disposition=default,attached_pic,timed_thumbnails",
            "-of", "json",
        )

        fun parse(output: String): MediaProbe {
            val json = JSONObject(output)
            val streams = json.optJSONArray("streams")
            val all = (0 until (streams?.length() ?: 0)).mapNotNull { streams?.optJSONObject(it) }
            fun JSONObject.marked(name: String) = optJSONObject("disposition")?.optInt(name) == 1
            val (covers, videos) = all.filter { it.optString("codec_type") == "video" }
                .partition { it.marked("attached_pic") && !it.marked("timed_thumbnails") }
            return MediaProbe(
                formats = json.optJSONObject("format")?.optString("format_name").orEmpty().split(','),
                audio = all.filter { it.optString("codec_type") == "audio" }
                    .map { Audio(it.getInt("index"), it.optString("codec_name"), it.marked("default")) },
                hasCover = covers.isNotEmpty(),
                hasVideo = videos.isNotEmpty(),
            )
        }
    }
}

/** [hasCover] is true only when every picture in [file] is known to be a cover. */
internal class SoundFile(val file: File, val hasCover: Boolean)

/** The ffprobe name of each container in [AUDIO_MIME_TYPES]. */
private val containerFormats = mapOf(
    "m4a" to "m4a", "opus" to "ogg", "ogg" to "ogg", "webm" to "webm", "mp3" to "mp3",
    "aac" to "aac", "flac" to "flac", "mka" to "matroska", "wav" to "wav",
)

/**
 * Where each codec can be copied without a change. Another codec is refused and never converted: big-endian PCM does not
 * fit into WAV, and FFmpeg does not always copy ALAC from another container exactly.
 */
private val copyTargets = mapOf(
    "aac" to "m4a", "mp3" to "mp3", "opus" to "opus", "vorbis" to "ogg", "flac" to "flac",
    "pcm_u8" to "wav", "pcm_s16le" to "wav", "pcm_s24le" to "wav", "pcm_s32le" to "wav", "pcm_f32le" to "wav", "pcm_f64le" to "wav",
)

/** Copies one stream as it is. There is no encoder in this command, so it can only copy or fail. */
internal fun copyAudioArguments(source: File, stream: Int, target: File) = listOf(
    "-nostdin", "-v", "error", "-y", "-i", source.absolutePath, "-map", "0:$stream", "-c", "copy", target.absolutePath,
)

/**
 * Keeps [file] when it is an audio file already, with its cover. Otherwise it is replaced by a copy of its sound.
 * The result never contains video.
 */
internal fun soundOf(
    file: File,
    probe: (File) -> MediaProbe,
    copy: (source: File, stream: Int, target: File) -> Unit,
): SoundFile {
    val media = probe(file)
    val sound = media.audio.firstOrNull { it.isDefault } ?: media.audio.firstOrNull()
        ?: throw IOException("Audio verification failed: the source has no audio")
    val isAudioFile = containerFormats[file.extension.lowercase()] in media.formats && containerMatchesExtension(file)
    if (isAudioFile && !media.hasVideo) return SoundFile(file, media.hasCover)

    val extension = copyTargets[sound.codec]
        ?: throw IOException("Audio verification failed: the original audio does not fit a supported audio file")
    val folder = file.absoluteFile.parentFile
    val staged = File(folder, "${file.nameWithoutExtension}.audio.$extension")
    try {
        copy(file, sound.index, staged)
        val copied = probe(staged)
        if (copied.audio.singleOrNull()?.codec != sound.codec || copied.hasVideo || copied.hasCover) {
            throw MediaVerificationException("Downloaded media failed verification: the audio was not copied as it is")
        }
        val target = File(folder, "${file.nameWithoutExtension}.$extension")
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        if (target.name != file.name) file.delete()
        return SoundFile(target, hasCover = false)
    } finally {
        staged.delete()
    }
}
