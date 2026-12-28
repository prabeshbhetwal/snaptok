package app.snaptok.core

/** Use the shorter edge so portrait 1080×1920 videos are labelled 1080p. */
object VideoQuality {
    val defaults = listOf(0, 2160, 1440, 1080, 720, 480, 360, 240)
    /**
     * Lower bounds for the shorter edge, largest first. Each is a fifth below the last, while standard sizes of one
     * video differ by at least a quarter. Two of them therefore never share a step, even for ultrawide video.
     */
    private val steps = generateSequence(4320) { it * 4 / 5 }.takeWhile { it >= 144 }.toList()

    fun label(height: Int) = if (height == 0) "Best available" else "${height}p"

    /**
     * Resolution decides first and the container second. MP4 is preferred within a step, so a video whose best size
     * exists only as VP9 or AV1 in WebM is saved as WebM instead of as a smaller MP4.
     */
    fun selector(height: Int): String {
        val limits = if (height == 0) listOf("") else listOf("[height<=$height]", "[width<=$height]")
        val stepped = steps.filter { height == 0 || it <= height }.flatMap { step ->
            // Some sources report only a height. Formats without any size are left to the last group.
            limits.map { limit -> withSound("[height>=$step][width>=?$step]$limit") }
        }
        // Exhaust formats with sound before choosing a genuinely silent stream.
        return (stepped + withSound("") + "bestvideo").joinToString("/")
    }

    private fun withSound(filter: String): String {
        // yt-dlp's bare "best" also accepts audio-only posts. Keep unknown codecs eligible for direct MP4 links.
        val combined = "best[vcodec!=?none][acodec!=?none]"
        return listOf(
            "bestvideo[ext=mp4]$filter+bestaudio[ext=m4a]",
            "$combined[ext=mp4]$filter",
            "bestvideo[ext=mp4]$filter+bestaudio",
            "bestvideo[ext=webm]$filter+bestaudio[ext=webm]",
            "bestvideo$filter+bestaudio",
            "$combined$filter",
        ).joinToString("/")
    }

    /** Equal sizes prefer the higher frame rate, then H.264, which more phones can play than AV1. */
    fun sort(height: Int): String = (if (height == 0) "res" else "res:$height") + ",fps,+vcodec:h264"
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
data class MediaChoice(val index: Int, val title: String, val url: String = "")
data class AvailableQualities(
    val url: String,
    val title: String,
    val heights: List<Int>,
    val items: List<MediaChoice> = emptyList(),
    val isPlaylist: Boolean = false,
)
