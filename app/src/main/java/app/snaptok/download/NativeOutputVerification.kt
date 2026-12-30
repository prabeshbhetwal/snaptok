package app.snaptok.download

import android.media.MediaMetadataRetriever
import app.snaptok.core.DownloadDiagnostics
import app.snaptok.data.DownloadJob
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal class MediaVerificationException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class AudioOnlySourceException : IOException("This file has audio but no video. Choose Audio only in Options.")

/** The audio files that SnapTok saves, by extension. Another file must not be saved under one of these names. */
internal val AUDIO_MIME_TYPES = mapOf(
    "m4a" to "audio/mp4", "opus" to "audio/ogg", "ogg" to "audio/ogg", "webm" to "audio/webm", "mp3" to "audio/mpeg",
    "aac" to "audio/aac", "flac" to "audio/flac", "mka" to "audio/x-matroska",
    // Android's own name for WAV. With another name, a published file could get a second extension.
    "wav" to "audio/x-wav",
)

/** Set when the engine found no sound in the source of an audio job, which another attempt cannot change. */
internal fun audioSourceFailure(job: DownloadJob, stderr: String?): IOException? {
    if (!job.audioOnly) return null
    val errors = stderr.orEmpty().lines().filter { it.startsWith("ERROR:") }
    val silent = errors.any { "Requested format is not available" in it || "unable to obtain file audio codec" in it }
    return if (silent) IOException("Audio verification failed: the source has no audio") else null
}

internal fun clearPreviousNativeOutput(directory: File) {
    val files = directory.listFiles() ?: throw IOException("Could not read the download folder")
    for (file in files) {
        val suffix = nativeOutputName.matchEntire(file.name)?.groupValues?.get(1) ?: continue
        val finishedMedia = '.' !in suffix && suffix !in resumableSuffixes
        val sidecarSubtitle = file.extension.lowercase() in subtitleSuffixes
        // Keep split streams and partial fragments for yt-dlp to resume.
        if ((finishedMedia || sidecarSubtitle || suffix == "info.json") && file.isFile && !file.delete()) {
            throw IOException("Could not clear a previous download attempt")
        }
    }
}

/** The name that this attempt gave its only item. The info file is written first, and never survives into the next attempt. */
internal fun stagedName(directory: File): String =
    directory.list().orEmpty().firstOrNull { stagedInfo.matches(it) }?.removeSuffix(".info.json") ?: "video"

/** A single video, or one item of a post, which has its id after the "=" so that it never resumes the files of another item. */
private val nativeOutputName = Regex("video(?:-[0-9]{3,})?(?:=[^.]+)?\\.(.+)")
private val stagedInfo = Regex("video(?:=[^.]+)?\\.info\\.json")
private val resumableSuffixes = setOf("part", "ytdl")
private val subtitleSuffixes = setOf("srt", "vtt")

/** An extension must not promise a container that the file does not have. Formats without a rule here are left alone. */
internal fun containerMatchesExtension(file: File): Boolean {
    val header = ByteArray(64)
    val size = file.inputStream().use { it.read(header).coerceAtLeast(0) }
    val text = String(header, 0, size, Charsets.ISO_8859_1)
    fun ebml(type: String) = text.startsWith("\u001A\u0045\u00DF\u00A3") && type in text
    return when (file.extension.lowercase()) {
        "mp4", "m4a" -> text.drop(4).take(4) in isoBoxes
        "webm" -> ebml("webm")
        "mkv", "mka" -> ebml("matroska")
        "opus", "ogg" -> text.startsWith("OggS")
        // An ID3 tag can come before the FLAC data.
        "flac" -> text.startsWith("fLaC") || text.startsWith("ID3")
        "wav" -> (text.startsWith("RIFF") || text.startsWith("RF64")) && text.startsWith("WAVE", 8)
        else -> true
    }
}

/** What an ISO media file can begin with. Older QuickTime files have no ftyp box. */
private val isoBoxes = setOf("ftyp", "styp", "moov", "mdat", "free", "skip", "wide")

/**
 * [container] is the user's choice: "auto" accepts MP4 and WebM, and any other value must be met exactly.
 * [sidecars] are saved together with [file], so [maxBytes] covers them too.
 * [hasCover] says that the only picture in an audio file is known to be its cover. See [soundOf].
 */
internal fun verifyNativeOutput(
    file: File,
    audioOnly: Boolean,
    maxBytes: Long,
    metadata: JSONObject?,
    extractorOutput: String,
    container: String = "auto",
    sidecars: List<File> = emptyList(),
    hasCover: Boolean = false,
) {
    DownloadDiagnostics.skipReason(extractorOutput)?.let { throw IllegalStateException(it) }
    check(file.isFile) { "No downloadable media returned" }
    val bytes = file.length()
    check(bytes + sidecars.sumOf(File::length) <= maxBytes) { "Video exceeds the selected file size limit" }
    if (bytes <= 0) throw MediaVerificationException("Downloaded media failed verification: the file is empty")
    if (audioOnly && file.extension.lowercase() !in AUDIO_MIME_TYPES) {
        throw IOException("Audio verification failed: unsupported audio file")
    }
    if (!containerMatchesExtension(file) || (!audioOnly && container != "auto" && !file.extension.equals(container, ignoreCase = true))) {
        throw MediaVerificationException("Downloaded media failed verification: unexpected container")
    }

    try {
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(file.absolutePath)
            val durationMs = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (durationMs <= 0) throw MediaVerificationException("Downloaded media failed verification: no playable duration")

            val hasVideo = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (audioOnly) {
                if (!hasAudio || (hasVideo && !hasCover)) throw IOException("Audio verification failed after extraction")
            } else {
                if (!hasVideo && hasAudio && metadata?.optBoolean("direct") == true &&
                    metadata.optString("extractor_key") == "Generic"
                ) throw AudioOnlySourceException()
                if (!hasVideo) throw MediaVerificationException("Downloaded media failed verification: no video stream")
                if (!hasAudio && metadata?.reportsAudio() == true) throw IOException("Audio verification failed after merging")
            }
        }
    } catch (error: RuntimeException) {
        throw MediaVerificationException("Downloaded media failed verification: Android could not read the file", error)
    }
}

private fun JSONObject.reportsAudio(): Boolean = hasAudioCodec() ||
    arrayContainsAudio("requested_formats") || arrayContainsAudio("requested_downloads", includeRequestedFormats = true) ||
    arrayContainsAudio("formats")

private fun JSONObject.arrayContainsAudio(key: String, includeRequestedFormats: Boolean = false): Boolean {
    val entries = optJSONArray(key) ?: return false
    return (0 until entries.length()).any { index ->
        val entry = entries.optJSONObject(index) ?: return@any false
        entry.hasAudioCodec() || (includeRequestedFormats && entry.arrayContainsAudio("requested_formats"))
    }
}

private fun JSONObject.hasAudioCodec(): Boolean {
    val codec = (opt("acodec") as? String)?.trim().orEmpty()
    return codec.isNotEmpty() && !codec.equals("none", ignoreCase = true) && !codec.equals("null", ignoreCase = true)
}
