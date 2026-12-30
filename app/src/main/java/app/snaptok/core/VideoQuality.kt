package app.snaptok.core

/** Use the shorter edge so portrait 1080×1920 videos are labelled 1080p. */
object VideoQuality {
    val defaults = listOf(0, 2160, 1440, 1080, 720, 480, 360, 240)
    fun label(height: Int) = if (height == 0) "Best available" else "${height}p"

    /**
     * yt-dlp ranks the formats by [sort] and this takes the best of them. Sound comes before silence.
     * Its bare "best" also accepts audio-only posts. Formats with unknown codecs stay eligible for direct MP4 links.
     */
    const val SELECTOR = "bestvideo*+bestaudio/best[vcodec!=?none][acodec!=?none]/bestvideo*"

    /**
     * Resolution decides first, before a preference of the source: this order replaces yt-dlp's own, which starts with
     * that preference. The snaptok_plan plugin keeps damaged and watermarked formats last.
     *
     * yt-dlp compares the shorter edge, takes the largest size within the limit, and takes the smallest one above it
     * when nothing fits. The snaptok_plan plugin keeps to the same limit when it leaves out what does not belong in MP4.
     * Equal sizes prefer the higher frame rate, then what the source prefers, then MP4, then H.264,
     * which more phones can play than AV1.
     */
    fun sort(height: Int): String = "hasvid," + (if (height == 0) "res" else "res:$height") + ",fps,preference,vext,hasaud,+vcodec:h264"
    fun format(extension: String, height: Int, width: Int, videoCodec: String?, audioCodec: String?) =
        VideoFormat(extension, height, videoCodec != "none" && (height > 0 || width > 0 || videoCodec != null), audioCodec != "none", width)
    fun heights(formats: List<VideoFormat>): List<Int> {
        val videos = formats.filter { it.hasVideo && it.resolution in 1..4320 }
        return videos.map { it.resolution }.distinct().sortedDescending()
    }
}
data class VideoFormat(val extension: String, val height: Int, val hasVideo: Boolean, val hasAudio: Boolean, val width: Int = height) {
    val resolution: Int get() = if (width > 0) minOf(width, height) else height
}
/** [index] is stored with the job. [position] is shown to the user, and is null for a choice that covers every item. */
data class MediaChoice(val index: Int, val title: String, val url: String = "", val position: Int? = index)
data class AvailableQualities(
    val url: String,
    val title: String,
    val heights: List<Int>,
    val items: List<MediaChoice> = emptyList(),
    val isPlaylist: Boolean = false,
    /** The playlist was read only up to the requested limit, so it may hold more. */
    val capReached: Boolean = false,
    /** Playlist items within that limit that the source withheld or that have no usable link. They are not in [items]. */
    val unreadable: Int = 0,
    val preview: PostPreview? = null,
) {
    private val everything = items.firstOrNull { it.position == null }?.index

    fun selectAll(): Set<Int> = everything?.let(::setOf) ?: items.map { it.index }.toSet()

    /** The whole post already contains its items, so it is never combined with one of them. */
    fun select(selected: Set<Int>, index: Int, chosen: Boolean): Set<Int> = when {
        !chosen -> selected - index
        index == everything -> setOf(index)
        else -> selected - setOfNotNull(everything) + index
    }
}

data class PostPreview(val creator: String?, val durationSeconds: Long?, val estimatedBytes: Long?, val thumbnail: String?)
