package app.snaptok.download

import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.math.abs

/** An Instagram post is saved whole unless one later item was chosen. Item 1 is also the default of older queued jobs. */
internal fun savesWholePost(job: DownloadJob) =
    !job.audioOnly && job.itemIndex == 1 && InstagramPhotoPost.isSource(job.url)

/** Some items of a post could not be saved. [cause] decides whether another attempt could still get them. */
class IncompletePost(val message: String, val cause: Exception)

/** The native engine lists photos but cannot save them, so a post without videos takes the photo album route. */
internal class PhotoOnlyPostException(val post: PhotoPost) : IOException("This post contains only photos.")

/** One entry of a post, numbered from 1 in the order of the source. */
internal class CarouselItem(val number: Int, val metadata: JSONObject?, val media: File?) {
    private val hasFormats = (metadata?.optJSONArray("formats")?.length() ?: 0) > 0
    /** A video that the source withheld still has a duration. Its cover must not pass for a photo. */
    val isPhoto = metadata != null && media == null && !hasFormats && metadata.isNull("duration")
    val withheld = metadata != null && media == null && !hasFormats && !isPhoto

    /** Largest first. Instagram mixes square crops into the sizes of a photo that is not square. */
    val photoUrls: List<String> by lazy {
        val images = metadata?.optJSONArray("thumbnails")
        val all = (0 until (images?.length() ?: 0)).mapNotNull { index ->
            val image = images?.optJSONObject(index) ?: return@mapNotNull null
            val url = image.opt("url") as? String ?: return@mapNotNull null
            if (isInstagramPhotoMedia(url)) Image(url, image.optInt("width"), image.optInt("height")) else null
        }
        val sized = all.filter { it.width > 0 && it.height > 0 }
        val uncropped = sized.filter { abs(it.shape - 1) > SHAPE_TOLERANCE }.ifEmpty { sized }
            .sortedByDescending { it.width.toLong() * it.height }
        val original = uncropped.firstOrNull() ?: return@lazy all.map { it.url }.distinct().take(MAX_PHOTO_URLS)
        uncropped.filter { abs(it.shape / original.shape - 1) <= SHAPE_TOLERANCE }.map { it.url }.distinct().take(MAX_PHOTO_URLS)
    }

    private class Image(val url: String, val width: Int, val height: Int) {
        val shape = width.toDouble() / height
    }

    private companion object {
        const val SHAPE_TOLERANCE = 0.02
        const val MAX_PHOTO_URLS = 4
    }
}

private val itemInfo = Regex("video-([0-9]{3,})\\.info\\.json")
private val itemStart = Regex("(?m)^\\[download] Downloading item ([0-9]+) of [0-9]+\\s*$")

/** Reads the numbered files of a native post download, or null when the source returned a single video. */
internal fun readCarousel(directory: File): List<CarouselItem>? {
    val metadata = directory.listFiles().orEmpty().mapNotNull { file ->
        val number = itemInfo.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
        runCatching { JSONObject(file.readText()) }.getOrNull()?.let { number to it }
    }.toMap()
    if (metadata.isEmpty()) return null
    val count = maxOf(metadata.keys.max(), metadata.values.maxOf { it.optInt("playlist_count") })
    return (1..count).map { number ->
        val name = "video-${number.toString().padStart(3, '0')}"
        CarouselItem(number, metadata[number], listOf("mp4", "webm", "mkv").map { File(directory, "$name.$it") }.firstOrNull(File::isFile))
    }
}

/**
 * Collects every item in order. Photos are fetched here because the native engine saves only videos.
 * A missing item is reported through [DownloadedVideo.incomplete] and never dropped silently.
 */
internal fun collectCarousel(
    items: List<CarouselItem>,
    stdout: String,
    stderr: String,
    savePhoto: (CarouselItem) -> File,
    verifyVideo: (File, JSONObject?) -> Unit,
): DownloadedVideo {
    val details = items.firstNotNullOf { it.metadata }
    fun text(key: String, limit: Int) = (details.opt(key) as? String).orEmpty().take(limit)
    val title = text("title", 160).ifBlank { "Instagram post" }
    val creator = text("uploader", 200)
    val caption = text("description", 4000)
    val id = text("playlist_id", 200)
    if (items.all { it.isPhoto }) {
        throw PhotoOnlyPostException(PhotoPost(id, caption.take(100).ifBlank { title }, creator, caption, items.map { it.photoUrls }))
    }

    val saved = mutableListOf<DownloadedVideo>()
    val missing = mutableListOf<Pair<CarouselItem, Exception>>()
    for (item in items) {
        try {
            val file = when {
                item.media != null -> item.media.also { verifyVideo(it, item.metadata) }
                item.isPhoto -> savePhoto(item)
                else -> throw missingVideo(item, stdout, stderr)
            }
            saved += DownloadedVideo(
                file = file,
                title = "${item.number}/${items.size} · $title",
                creator = creator,
                caption = caption,
                sourceId = if (id.isBlank()) "" else "Instagram:$id",
                photo = item.isPhoto,
                verified = !item.isPhoto,
            )
        } catch (error: IOException) {
            if (error is InterruptedIOException && error !is SocketTimeoutException) throw error
            missing += item to error
        } catch (error: IllegalStateException) {
            missing += item to error
        }
    }
    val failures = missing.map { (_, error) -> error to FailurePolicy.classify(error) }
    val cause = (failures.firstOrNull { it.second.retryable } ?: failures.firstOrNull())?.first
    if (saved.isEmpty()) throw checkNotNull(cause)
    val incomplete = cause?.let {
        val numbers = missing.joinToString { (item, _) -> item.number.toString() }
        IncompletePost(
            "${saved.size} of ${items.size} items were saved. Missing: ${if (missing.size == 1) "item" else "items"} $numbers. " +
                failures.map { failure -> failure.second.message }.distinct().joinToString(" "),
            it,
        )
    }
    return saved.first().copy(title = "${items.size} items · $title", extraOutputs = saved.drop(1), incomplete = incomplete)
}

private fun missingVideo(item: CarouselItem, stdout: String, stderr: String): Exception {
    val starts = itemStart.findAll(stdout).toList()
    val start = starts.indexOfFirst { it.groupValues[1].toIntOrNull() == item.number }
    if (start >= 0) {
        val end = starts.getOrNull(start + 1)?.range?.first ?: stdout.length
        DownloadDiagnostics.skipReason(stdout.substring(starts[start].range.last + 1, end))?.let { return IllegalStateException(it) }
    }
    if (item.withheld) return PhotoPostException("Instagram did not provide this video.")
    // Every photo also produces a "no formats" error. Only the remaining errors can explain a missing video.
    val errors = stderr.lineSequence()
        .filter { it.trimStart().startsWith("ERROR:", ignoreCase = true) && "No video formats found!" !in it }
        .joinToString("\n")
    return NativeExtractorException(errors.ifBlank { "The download engine exited before returning media." })
}
