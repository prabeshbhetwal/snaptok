package app.snaptok.download

import app.snaptok.core.DownloadDiagnostics
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.ItemPlace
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

/**
 * No item is known to be a video, so the photo album route may save this post as a real album.
 * [post] is set only when the source confirmed that every one of its [count] items is a photo.
 */
internal class PhotoOnlyPostException(
    val count: Int,
    val post: PhotoPost?,
    private val name: String,
    val savePartly: () -> DownloadedVideo,
) : IOException("This post contains only photos.") {
    /**
     * The public embed confirms on its own that it lists only photos, but it must not be shorter than the post.
     * Either way the album has the same [name], because files are named after it.
     */
    fun album(embedded: PhotoPost?): PhotoPost? = (embedded?.takeIf { it.images.size >= count } ?: post)?.copy(title = name)
}

/** The returned items of a post. [counted] is true only when the source stated the total, and the list then covers it. */
internal class SourcePost(val items: List<CarouselItem>, val counted: Boolean)

/** One entry of a post, numbered from 1 in the order of the source. */
internal class CarouselItem(val number: Int, val metadata: JSONObject?, val media: File?, val subtitles: List<File> = emptyList()) {
    /** What the source called this item. The snaptok_instagram plugin records it. */
    private val kind = metadata?.opt("snaptok_kind") as? String
    private val hasFormats = (metadata?.optJSONArray("formats")?.length() ?: 0) > 0
    val isVideo = media != null || hasFormats || kind == "video" || metadata?.isNull("duration") == false
    /** The source id that the item has on its own, or blank. */
    val sourceId = (metadata?.opt("id") as? String).orEmpty().let { if (it.isBlank()) "" else "Instagram:$it" }
    /** A withheld video also has a cover and no formats, so only the source can say that an item is a photo. */
    val isPhoto = kind == "photo" && !isVideo

    /** Why the source gave nothing to download, or null when it did. */
    val withheld = when {
        metadata == null || media != null || hasFormats || isPhoto -> null
        isVideo -> "Instagram did not provide this video."
        kind == "unavailable" -> "Instagram did not provide this item."
        else -> "Instagram did not say whether this item is a photo or a video."
    }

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

private val itemInfo = Regex("video-([0-9]{3,})(?:=[^.]+)?\\.info\\.json")
private val itemMedia = Regex("video-([0-9]{3,})(?:=[^.]+)?\\.(?:mp4|webm|mkv)")
private val itemSubtitle = Regex("video-([0-9]{3,})(?:=[^.]+)?\\..+\\.(?:srt|vtt)")
private val itemStart = Regex("(?m)^\\[download] Downloading item ([0-9]+) of [0-9]+\\s*$")

/** Reads the numbered files of a native post download, or null when the source returned a single video. */
internal fun readCarousel(directory: File): SourcePost? {
    val files = directory.listFiles().orEmpty()
    fun number(name: Regex, file: File) = name.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
    val metadata = files.mapNotNull { file ->
        val number = number(itemInfo, file) ?: return@mapNotNull null
        runCatching { JSONObject(file.readText()) }.getOrNull()?.let { number to it }
    }.toMap()
    if (metadata.isEmpty()) return null
    // yt-dlp counts only the items it could read. The plugin records the total that the source stated, if it did.
    val declared = metadata.values.maxOf { it.optInt("snaptok_count") }
    val count = maxOf(metadata.keys.max(), declared, metadata.values.maxOf { it.optInt("playlist_count") })
    val items = (1..count).map { number ->
        CarouselItem(
            number,
            metadata[number],
            files.firstOrNull { number(itemMedia, it) == number && it.isFile },
            files.filter { number(itemSubtitle, it) == number && it.length() > 0 }.sortedBy { it.name }.take(2),
        )
    }
    return SourcePost(items, counted = declared > 0)
}

/**
 * Collects every item in order. Photos are fetched here because the native engine saves only videos.
 * A missing item is reported through [DownloadedVideo.incomplete] and never dropped silently.
 *
 * [maxBytes] covers the whole post. [confirmTotal] asks a second source for the number of items when the first one did
 * not state it. Without either, everything is saved but the post is reported as unconfirmed.
 * [cookiesPaused] tells the user why the source may have withheld an item.
 */
internal fun collectCarousel(
    post: SourcePost,
    stdout: String,
    stderr: String,
    maxBytes: Long,
    savePhoto: (item: CarouselItem, limit: Long) -> File,
    verifyVideo: (File, JSONObject?) -> Unit,
    cookiesPaused: Boolean = false,
    confirmTotal: () -> Int? = { null },
): DownloadedVideo {
    val details = post.items.firstNotNullOf { it.metadata }
    fun text(key: String, limit: Int) = (details.opt(key) as? String).orEmpty().take(limit)
    // The title of the post itself does not depend on which items are readable.
    val title = text("playlist_title", 160).ifBlank { text("title", 160) }.ifBlank { "Instagram post" }
    val creator = text("uploader", 200)
    val caption = text("description", 4000)
    val id = text("playlist_id", 200)
    val sourceId = if (id.isBlank()) "" else "Instagram:$id"
    val name = caption.take(100).ifBlank { title }

    fun collect(): DownloadedVideo {
        val saved = mutableListOf<DownloadedVideo>()
        val subtitles = mutableMapOf<Int, List<DownloadedVideo>>()
        val missing = mutableListOf<Pair<CarouselItem, Exception>>()
        var unconfirmed: Exception? = null
        val total = if (post.counted) post.items.size else try {
            // A total below what was already returned is wrong, so it confirms nothing.
            confirmTotal()?.takeIf { it >= post.items.size }
        } catch (error: IOException) {
            if (error is InterruptedIOException && error !is SocketTimeoutException) throw error
            unconfirmed = error
            null
        }
        val items = post.items + (post.items.size + 1..(total ?: 0)).map { CarouselItem(it, notReturned, null) }
        // The videos and their subtitles are staged already, so they count first and the photos share what is left.
        var left = maxBytes
        val oversized = items.filter { item ->
            val files = item.media?.let { listOf(it) + item.subtitles }.orEmpty()
            val bytes = files.sumOf { it.length() }
            (bytes > left).also { tooLarge -> if (tooLarge) files.forEach { it.delete() } else left -= bytes }
        }
        for (item in items) {
            try {
                val file = when {
                    item in oversized -> error("Video exceeds the selected file size limit")
                    item.media != null -> item.media.also { verifyVideo(it, item.metadata) }
                    item.isPhoto -> savePhoto(item, left).also { left -= it.length() }
                    else -> throw missingVideo(item, stdout, stderr, cookiesPaused)
                }
                val output = DownloadedVideo(
                    file = file,
                    title = "${item.number}/${items.size} · $title",
                    creator = creator,
                    caption = caption,
                    sourceId = sourceId,
                    photo = item.isPhoto,
                    verified = !item.isPhoto,
                    position = item.number,
                    fileTitle = name,
                    place = ItemPlace(sourceId, item.sourceId, item.number, items.size),
                )
                saved += output
                subtitles[item.number] = item.subtitles.mapIndexed { index, subtitle ->
                    output.copy(
                        file = subtitle,
                        title = "${output.title} (${subtitle.extension.uppercase()})",
                        subtitle = true,
                        verified = false,
                        // Item 3 has its subtitles at 103 and 203, so their names stay apart and never shift.
                        position = (index + 1) * 100 + item.number,
                        place = output.place?.let { subtitlePlace(it, subtitle) },
                    )
                }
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
        val uncounted = if (total != null) "" else "Instagram did not say how many items this post has. Open the original post to check."
        val incomplete = if (cause != null) {
            val numbers = missing.joinToString { (item, _) -> item.number.toString() }
            IncompletePost(
                "${saved.size} of ${items.size} items were saved. Missing: ${if (missing.size == 1) "item" else "items"} $numbers. " +
                    (failures.map { it.second.message } + uncounted).filter(String::isNotEmpty).distinct().joinToString(" "),
                cause,
            )
        } else if (total == null) {
            IncompletePost(
                "${if (saved.size == 1) "1 item was" else "${saved.size} items were"} saved. $uncounted",
                unconfirmed ?: PhotoPostException(uncounted),
            )
        } else null
        val outputs = saved.flatMap { listOf(it) + subtitles[it.position].orEmpty() }
        return outputs.first().copy(title = "${items.size} items · $title", extraOutputs = outputs.drop(1), incomplete = incomplete)
    }

    if (post.items.any { it.isVideo }) return collect()
    val confirmed = post.counted && post.items.all { it.isPhoto && it.photoUrls.isNotEmpty() }
    val album = if (confirmed) PhotoPost(id, name, creator, caption, post.items.map { it.photoUrls }, itemIds = post.items.map { it.sourceId }) else null
    throw PhotoOnlyPostException(post.items.size, album, name, ::collect)
}

/** Subtitles are told apart by language and format, which the end of the file name gives. */
internal fun subtitlePlace(item: ItemPlace, subtitle: File): ItemPlace? =
    if (item.id.isEmpty()) null else item.copy(id = "${item.id}/${subtitle.name.substringAfter('.')}")

private val notReturned get() = JSONObject().put("snaptok_kind", "unavailable")

private const val COOKIES_PAUSED =
    "Cookies Vault is paused, so this download ran without your sign-in cookies. Turn on Use cookies with downloads, then retry."

private fun missingVideo(item: CarouselItem, stdout: String, stderr: String, cookiesPaused: Boolean): Exception {
    val starts = itemStart.findAll(stdout).toList()
    val start = starts.indexOfFirst { it.groupValues[1].toIntOrNull() == item.number }
    if (start >= 0) {
        val end = starts.getOrNull(start + 1)?.range?.first ?: stdout.length
        DownloadDiagnostics.skipReason(stdout.substring(starts[start].range.last + 1, end))?.let { return IllegalStateException(it) }
    }
    item.withheld?.let { return PhotoPostException(if (cookiesPaused) "$it $COOKIES_PAUSED" else it) }
    // Every photo also produces a "no formats" error. Only the remaining errors can explain a missing video.
    val errors = stderr.lineSequence()
        .filter { it.trimStart().startsWith("ERROR:", ignoreCase = true) && "No video formats found!" !in it }
        .joinToString("\n")
    val failure = NativeExtractorException(errors.ifBlank { "The download engine exited before returning media." })
    return if (cookiesPaused) CookiesPausedException(failure) else failure
}
