package app.snaptok.data

import org.json.JSONArray
import org.json.JSONObject

/** [unfinished] marks a file published by an attempt that has not been Saved, unlike one kept from an earlier save. */
data class MediaOutput(val uri: String, val mimeType: String, val label: String, val unfinished: Boolean = false)

internal fun fallbackMimeType(audioOnly: Boolean, container: String, audioFormat: String): String =
    if (audioOnly) {
        when (audioFormat.lowercase()) {
            "opus", "ogg" -> "audio/ogg"
            "webm" -> "audio/webm"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            else -> "audio/mp4"
        }
    } else {
        when (container.lowercase()) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> "video/mp4"
        }
    }

internal fun parseMediaOutputs(
    requestKey: String,
    outputsJson: String,
    mediaUri: String?,
    audioOnly: Boolean,
    title: String,
    container: String,
    audioFormat: String,
): List<MediaOutput> {
    // Older exports inherited source receipts; an export owns only its primary file.
    val values = if (requestKey.startsWith("export:")) emptyList() else runCatching {
        val json = JSONArray(outputsJson)
        (0 until json.length()).map { index ->
            json.getJSONObject(index).let {
                MediaOutput(it.getString("uri"), it.getString("mimeType"), it.getString("label"), it.optBoolean("unfinished"))
            }
        }
    }.getOrDefault(emptyList())
    return values.ifEmpty {
        mediaUri?.let { listOf(MediaOutput(it, fallbackMimeType(audioOnly, container, audioFormat), title)) } ?: emptyList()
    }
}

fun DownloadJob.exportCopy(id: String, audio: Boolean): DownloadJob = copy(
    id = id, createdAt = System.currentTimeMillis(),
    title = (if (audio) "Audio · " else "Clip · ") + title,
    destinationLabel = if (audio && destinationTreeUri == null) "Music · Music/SnapTok" else destinationLabel,
    audioOnly = audio, status = JobStatus.SAVED, mediaUri = null, outputsJson = "[]",
    container = "mp4", audioFormat = "m4a",
    sourceId = "", requestKey = "export:$id"
)

fun DownloadJob.outputs(): List<MediaOutput> = parseMediaOutputs(
    requestKey = requestKey,
    outputsJson = outputsJson,
    mediaUri = mediaUri,
    audioOnly = audioOnly,
    title = title,
    container = container,
    audioFormat = audioFormat,
)
/**
 * The only files that may be offered as partial files to delete. The rest of an unsaved entry's files may be good ones
 * from an earlier save, and entries written before this was recorded count as such.
 */
fun DownloadJob.unfinishedOutputs(): List<MediaOutput> = when {
    status == JobStatus.SAVED -> emptyList()
    requestKey.startsWith("export:") -> outputs()
    else -> outputs().filter { it.unfinished }
}
fun encodeOutputs(values: List<MediaOutput>): String = JSONArray().apply {
    values.forEach {
        val json = JSONObject().put("uri", it.uri).put("mimeType", it.mimeType).put("label", it.label)
        put(if (it.unfinished) json.put("unfinished", true) else json)
    }
}.toString()
