package app.snaptok.download

import android.media.MediaMetadataRetriever
import app.snaptok.core.DownloadDiagnostics
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal class MediaVerificationException(message: String, cause: Throwable? = null) : IOException(message, cause)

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
        "mkv" -> ebml("matroska")
        else -> true
    }
}

/** What an ISO media file can begin with. Older QuickTime files have no ftyp box. */
private val isoBoxes = setOf("ftyp", "styp", "moov", "mdat", "free", "skip", "wide")

/** [container] is the user's choice: "auto" accepts MP4 and WebM, and any other value must be met exactly. */
internal fun verifyNativeOutput(
    file: File,
    audioOnly: Boolean,
    maxBytes: Long,
    metadata: JSONObject?,
    extractorOutput: String,
    container: String = "auto",
) {
    DownloadDiagnostics.skipReason(extractorOutput)?.let { throw IllegalStateException(it) }
    check(file.isFile) { "No downloadable media returned" }
    val bytes = file.length()
    check(bytes <= maxBytes) { "Video exceeds the selected file size limit" }
    if (bytes <= 0) throw MediaVerificationException("Downloaded media failed verification: the file is empty")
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
                if (!hasAudio || hasVideo) throw IOException("Audio verification failed after extraction")
            } else {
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
