package app.snaptok.ui

import app.snaptok.data.DOWNLOAD_SIZE_LIMITS
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import java.net.URI

internal enum class DownloadRecoveryAction(val label: String) {
    WITHOUT_MUSIC("Retry without music"),
    RETRY("Retry"),
    CHOOSE_FOLDER("Change folder"),
    INCREASE_LIMIT("Increase limit"),
    OPEN_ORIGINAL("Open original post"),
    DELETE_PARTIAL("Delete partial files…"),
}

internal data class DownloadRecovery(val action: DownloadRecoveryAction?, val message: String?)

internal fun openableOriginalUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "https" && scheme != "http") return null
    if (uri.host.isNullOrBlank()) return null
    return trimmed
}

internal fun downloadStage(job: DownloadJob): String = when (job.status) {
    JobStatus.QUEUED -> when {
        job.charging && job.unmetered -> "Queued · unmetered network and charging required"
        job.charging -> "Queued · charging required"
        job.unmetered -> "Queued · unmetered network required"
        else -> "Queued"
    }
    JobStatus.DOWNLOADING -> when {
        job.progress <= 0 -> "Preparing download"
        job.progress >= 100 -> "Finishing media"
        else -> "Downloading"
    }
    JobStatus.RETRYING -> "Retrying automatically"
    JobStatus.SAVING -> "Verifying and saving"
    else -> job.status
}

internal fun activeDownload(job: DownloadJob) =
    job.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.SAVING, JobStatus.RETRYING)

internal val MAX_RETRY_SIZE_MB = DOWNLOAD_SIZE_LIMITS.last()

internal fun downloadRecovery(
    job: DownloadJob,
    hasPublishedOutputs: Boolean,
): DownloadRecovery {
    val message = job.error?.trim()?.takeIf { it.isNotBlank() }
    if (job.status == JobStatus.RETRYING) {
        return DownloadRecovery(
            null,
            message?.substringBefore(". ")?.let { if (it.endsWith('.')) it else "$it." },
        )
    }
    if (job.status != JobStatus.FAILED && job.status != JobStatus.CANCELLED) return DownloadRecovery(null, message)
    if (hasPublishedOutputs) return DownloadRecovery(DownloadRecoveryAction.DELETE_PARTIAL, message)
    if (job.requestKey.startsWith("export:") || job.requestKey.startsWith("import:")) return DownloadRecovery(null, message)
    if (job.status == JobStatus.CANCELLED) return DownloadRecovery(DownloadRecoveryAction.RETRY, message)

    val reason = message.orEmpty()
    val soundtrackIssue = reason.endsWith(RETRY_WITHOUT_MUSIC_GUIDANCE)
    val photoSizeLimit = reason == "The photo post exceeds the chosen size limit."
    return when {
        job.slideMusic && job.photoMode in listOf("slideshow", "both") &&
            (soundtrackIssue || reason.startsWith("This post has no accessible music.") ||
                reason.startsWith("The photos are available, but the music could not be downloaded.") ||
                reason.startsWith("The downloaded soundtrack has no playable audio.")) ->
            DownloadRecovery(
                DownloadRecoveryAction.WITHOUT_MUSIC,
                if (soundtrackIssue) reason.removeSuffix(RETRY_WITHOUT_MUSIC_GUIDANCE).trimEnd()
                else "The soundtrack is unavailable. You can retry this slideshow without music.",
            )
        reason.startsWith("The media exceeds your file size limit.") ||
            reason == "The photo post and slideshow exceed the chosen size limit." || photoSizeLimit -> {
            val canIncrease = job.maxSizeMb < MAX_RETRY_SIZE_MB
            val action = if (canIncrease) DownloadRecoveryAction.INCREASE_LIMIT else DownloadRecoveryAction.OPEN_ORIGINAL
            val detail = when {
                photoSizeLimit -> "The photo post reached a download size limit."
                canIncrease -> "The media exceeds this download’s ${job.maxSizeMb} MB limit."
                else -> "The media exceeds SnapTok’s $MAX_RETRY_SIZE_MB MB limit."
            }
            DownloadRecovery(action, detail)
        }
        reason.startsWith("Folder access was revoked.") || reason.startsWith("The selected folder is unavailable.") ||
            reason.startsWith("Cannot write to the selected folder.") ||
            reason.startsWith("A conflicting file already exists in the selected folder.") ||
            reason.startsWith("This folder provider cannot finish files safely.") ||
            reason == "Choose a writable destination folder." ||
            (job.destinationTreeUri != null && reason.startsWith("Storage access was denied.")) ->
            DownloadRecovery(
                DownloadRecoveryAction.CHOOSE_FOLDER,
                reason.substringBefore(". ").let { if (it.endsWith('.')) it else "$it." },
            )
        reason.startsWith("This video is private, removed or unavailable.") ||
            reason.startsWith("This post requires login or is not publicly accessible.") ||
            reason.startsWith("The source blocked this request.") ||
            reason.startsWith("The source is limiting requests.") ||
            reason.startsWith("This post has no supported video or TikTok photo album.") ||
            reason.startsWith("This post has no supported video or photo album.") ||
            reason.startsWith("This post does not contain a downloadable video.") ||
            reason.startsWith("Live streams cannot be saved.") ->
            DownloadRecovery(DownloadRecoveryAction.OPEN_ORIGINAL, message)
        reason.startsWith("The source is temporarily unavailable.") ||
            reason.startsWith("The download was interrupted.") ||
            reason.startsWith("Could not save the video. Check free storage,") ->
            DownloadRecovery(DownloadRecoveryAction.RETRY, message)
        else -> DownloadRecovery(null, message)
    }
}
