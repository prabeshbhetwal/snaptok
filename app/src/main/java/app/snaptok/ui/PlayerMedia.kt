package app.snaptok.ui

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import app.snaptok.data.DownloadJob
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.fallbackMimeType
import app.snaptok.data.isMedia
import app.snaptok.data.outputs
import app.snaptok.data.outputsWithPlaces
import java.util.Locale

private val itemLabel = Regex("^([0-9]{1,3})/[0-9]{1,3} · ")
private val languageTag = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*")

private val MediaOutput.isSidecar get() = mimeType == "text/vtt" || mimeType == "application/x-subrip"
private val MediaOutput.isPlayable get() = mimeType.startsWith("video/") || mimeType.startsWith("audio/")

/** The file that [DownloadJob.mediaUri] names. A subtitle is never opened as the media of an entry. */
internal fun DownloadJob.playingOutput(): MediaOutput? {
    val outputs = outputs()
    val named = outputs.firstOrNull { it.uri == mediaUri }
    if (named == null) mediaUri?.let { return MediaOutput(it, fallbackMimeType(audioOnly, container, audioFormat), title) }
    return named?.takeIf { it.isMedia } ?: outputs.firstOrNull { it.isMedia }
}

/** This entry reduced to [output], so that sharing it can never attach the rest of the post. */
internal fun DownloadJob.only(output: MediaOutput): DownloadJob =
    copy(mediaUri = output.uri, outputsJson = encodeOutputs(listOf(output.copy(unfinished = false, kept = false))))

/**
 * The subtitle files of [output] in saved order. A subtitle's place starts with the id of its video. Files without that
 * id are matched by the item number in their label, and any doubt leaves the subtitle out rather than on the wrong video.
 */
internal fun DownloadJob.sidecarsOf(output: MediaOutput): List<MediaOutput> {
    if (!output.isPlayable) return emptyList()
    val outputs = outputsWithPlaces()
    val place = outputs.firstOrNull { it.uri == output.uri }?.place
    val subtitles = outputs.filter { it.isSidecar }
    if (place != null && place.id.isNotEmpty()) {
        val named = subtitles.filter { it.place?.post == place.post && it.place?.id.orEmpty().startsWith("${place.id}/") }
        // A replaced video may be cut differently, so subtitles kept from the earlier save would not fit it.
        if (named.isNotEmpty()) return named.filter { it.kept == output.kept }
    }
    val onlyVideo = outputs.count { it.isPlayable && it.kept == output.kept } == 1
    return subtitles.filter { subtitle ->
        val number = itemLabel.find(subtitle.label)?.groupValues?.get(1)?.toInt()
        subtitle.place == null && subtitle.kept == output.kept && if (number != null) number == place?.position else onlyVideo
    }
}

private fun MediaOutput.subtitleLanguage(): String? = place?.id.orEmpty()
    .substringAfterLast('/', "").substringBeforeLast('.', "").substringAfterLast('.')
    .takeIf(languageTag::matches)

private fun subtitleName(tag: String?): String {
    if (tag == null) return "Subtitles"
    // yt-dlp marks the captions in the language of the video itself this way.
    val name = Locale.forLanguageTag(tag.removeSuffix("-orig")).getDisplayName(Locale.ENGLISH).ifBlank { tag }
    return if (tag.endsWith("-orig")) "$name (original)" else name
}

/** What is left once the file at [uri] could not be read, or null when that was not one of these subtitles. */
internal fun List<MediaOutput>.withoutFailed(uri: String): List<MediaOutput>? = filterNot { it.uri == uri }.takeIf { it.size < size }

/**
 * The first subtitle is shown at once, because files exist only when the user asked for subtitles. No language is set:
 * Media3's menu would show its name in place of the label, and two English files would look the same.
 */
internal fun subtitleTracks(sidecars: List<MediaOutput>): List<MediaItem.SubtitleConfiguration> {
    val names = sidecars.map { subtitleName(it.subtitleLanguage()) }
    val formatted = sidecars.mapIndexed { index, file ->
        val format = if (file.mimeType == "text/vtt") "VTT" else "SRT"
        if (names.count { it == names[index] } > 1) "${names[index]} · $format" else names[index]
    }
    return sidecars.mapIndexed { index, file ->
        val repeated = formatted.count { it == formatted[index] } > 1
        MediaItem.SubtitleConfiguration.Builder(file.uri.toUri())
            .setId(file.uri)
            .setMimeType(file.mimeType)
            .setLabel(if (repeated) "${formatted[index]} ${index + 1}" else formatted[index])
            .setSelectionFlags(if (index == 0) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
    }
}

internal fun DownloadJob.mediaItem(output: MediaOutput, sidecars: List<MediaOutput>): MediaItem = MediaItem.Builder()
    .setUri(output.uri)
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(creator).build())
    .setSubtitleConfigurations(subtitleTracks(sidecars))
    .build()

/** Resume points per file. Up to 2.1.1 they were stored per entry, which mixed up the videos of one post. */
internal class PlaybackPositions(private val store: SharedPreferences) {
    private fun key(job: DownloadJob, output: MediaOutput) = "${job.id}|${output.uri}"

    fun load(job: DownloadJob, output: MediaOutput): Long {
        // An old value says nothing about which of several videos it belongs to.
        val old = if (job.outputs().count { it.isPlayable } <= 1) store.getLong(job.id, 0L) else 0L
        return store.getLong(key(job, output), old)
    }

    fun save(job: DownloadJob, output: MediaOutput, position: Long) = store.edit {
        remove(job.id)
        if (position > 0L) putLong(key(job, output), position) else remove(key(job, output))
    }
}

internal data class PlayerProblem(val message: String, val canRetry: Boolean)

internal fun playbackProblem(errorCode: Int) = PlayerProblem(
    when (errorCode) {
        in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
            "This file cannot be opened. Check that it still exists in its folder and that SnapTok may still use that folder."
        in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED until PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ->
            "This phone cannot play this file's format, or the file is damaged. Try another app, or save it again in MP4."
        else -> "Playback stopped because of an error."
    },
    canRetry = true,
)

internal fun speedLabel(speed: Float): String = if (speed % 1f == 0f) "${speed.toInt()}×" else "$speed×"
