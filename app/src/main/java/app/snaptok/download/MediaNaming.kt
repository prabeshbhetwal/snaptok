package app.snaptok.download

import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadJob
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Deterministic, collision-free file naming and subfolder resolution for both MediaStore and SAF.
 *
 * When [DownloadJob.filenameTemplate] is `"id"` and [DownloadJob.subfolderMode] is `"none"`
 * (the defaults), output paths match SnapTok v1 (`SnapTok-<id>.<ext>` in `Movies/SnapTok/`),
 * preserving full upgrade compatibility and crash-recovery idempotency.
 */
object MediaNaming {
    const val TEMPLATE_ID = "id"
    const val TEMPLATE_TITLE = "title"
    const val TEMPLATE_CREATOR_TITLE = "creator_title"
    const val TEMPLATE_DATE_CREATOR_TITLE = "date_creator_title"
    const val TEMPLATE_PLATFORM_TITLE = "platform_title"

    const val SUBFOLDER_NONE = "none"
    const val SUBFOLDER_PLATFORM = "platform"
    const val SUBFOLDER_CREATOR = "creator"

    val TEMPLATES = listOf(
        TEMPLATE_ID to "Default (SnapTok ID)",
        TEMPLATE_TITLE to "Title",
        TEMPLATE_CREATOR_TITLE to "Creator - Title",
        TEMPLATE_DATE_CREATOR_TITLE to "Date - Creator - Title",
        TEMPLATE_PLATFORM_TITLE to "Platform - Title",
    )

    fun previewExample(templateId: String): String = when (templateId) {
        TEMPLATE_TITLE -> "Sunset reel-a4f8c2.mp4"
        TEMPLATE_CREATOR_TITLE -> "Creator - Sunset reel-a4f8c2.mp4"
        TEMPLATE_DATE_CREATOR_TITLE -> "20261212-Creator-Sunset reel-a4f8c2.mp4"
        TEMPLATE_PLATFORM_TITLE -> "TikTok-Sunset reel-a4f8c2.mp4"
        else -> "SnapTok-a4f8c2.mp4"
    }

    val SUBFOLDERS = listOf(
        SUBFOLDER_NONE to "No subfolders",
        SUBFOLDER_PLATFORM to "By platform",
        SUBFOLDER_CREATOR to "By creator",
    )

    private val dateFormat = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val illegalChars = Regex("[/\\\\:*?\"<>|\\u0000-\\u001F\\u007F]")
    private val multiSpace = Regex("\\s+")
    private val itemSuffixRegex = Regex("^(.*)-(\\d{3})$")

    fun fileName(job: DownloadJob, video: DownloadedVideo): String {
        val ext = sanitizeSegment(video.extension, maxLength = 10).ifBlank { "mp4" }
        if (job.filenameTemplate == TEMPLATE_ID) {
            return "SnapTok-${job.id}.$ext"
        }
        val tag = shortTag(job.id)
        val title = sanitizeSegment((video.fileTitle ?: video.title).ifBlank { job.title }, maxLength = 72).ifBlank { "Media" }
        val creator = sanitizeSegment(video.creator.ifBlank { job.creator }, maxLength = 36)
        val platform = sanitizeSegment(platformFolder(job.url), maxLength = 24).ifBlank { "Web" }
        val date = dateFormat.format(Instant.ofEpochMilli(job.createdAt).atZone(ZoneId.systemDefault()))

        val stem = when (job.filenameTemplate) {
            TEMPLATE_TITLE -> "$title-$tag"
            TEMPLATE_CREATOR_TITLE -> if (creator.isNotEmpty()) "$creator - $title-$tag" else "$title-$tag"
            TEMPLATE_DATE_CREATOR_TITLE -> if (creator.isNotEmpty()) "$date-$creator-$title-$tag" else "$date-$title-$tag"
            TEMPLATE_PLATFORM_TITLE -> "$platform-$title-$tag"
            else -> "SnapTok-${job.id}"
        }
        return "$stem.$ext"
    }

    fun subfolder(job: DownloadJob, video: DownloadedVideo): String? {
        return when (job.subfolderMode) {
            SUBFOLDER_PLATFORM -> sanitizeSegment(platformFolder(job.url), maxLength = 40).ifBlank { "Web" }
            SUBFOLDER_CREATOR -> {
                val creator = sanitizeSegment(video.creator.ifBlank { job.creator }, maxLength = 40)
                creator.ifBlank { sanitizeSegment(platformFolder(job.url), maxLength = 40).ifBlank { "Web" } }
            }
            else -> null
        }
    }

    fun relativeMediaStorePath(baseFolder: String, subfolder: String?): String {
        val root = baseFolder.trimEnd('/')
        return if (subfolder.isNullOrBlank()) "$root/" else "$root/$subfolder/"
    }

    internal fun platformFolder(url: String): String {
        return when (val label = videoPlatform(url)) {
            "Other HTTPS" -> "Web"
            else -> label
        }
    }

    internal fun shortTag(jobId: String): String {
        val match = itemSuffixRegex.matchEntire(jobId)
        return if (match != null) {
            val base = match.groupValues[1].filter(Char::isLetterOrDigit).takeLast(6).ifBlank { "item" }
            "$base-${match.groupValues[2]}"
        } else {
            jobId.filter(Char::isLetterOrDigit).takeLast(6).ifBlank { "media" }
        }
    }

    internal fun sanitizeSegment(raw: String, maxLength: Int = 64): String {
        val cleaned = raw
            .replace(illegalChars, " ")
            .replace(multiSpace, " ")
            .trim()
            .trim('.', ' ')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return ""
        return cleaned.take(maxLength).trimEnd('.', ' ')
    }
}
