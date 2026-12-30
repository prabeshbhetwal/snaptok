package app.snaptok.ui

import androidx.work.WorkInfo
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.usesPhotoPostRoute
import app.snaptok.data.DOWNLOAD_SIZE_LIMITS
import app.snaptok.data.DownloadJob
import app.snaptok.data.DownloadOptions
import app.snaptok.data.JobStatus
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import app.snaptok.data.unfinishedOutputs
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import java.net.URI

internal fun exportResultMessage(state: WorkInfo.State, receipt: DownloadJob?, error: String?): String = when {
    receipt?.status == JobStatus.SAVED -> "Export saved · ${receipt.destinationLabel}"
    state == WorkInfo.State.SUCCEEDED -> "Export finished. Check Library."
    receipt?.error != null -> receipt.error
    state == WorkInfo.State.CANCELLED -> "Export cancelled."
    else -> error ?: "The export could not finish. Try again from the original file."
}

internal fun formatSizeLimitMb(mb: Int): String =
    if (mb >= 1024 && mb % 1024 == 0) "${mb / 1024} GB" else "$mb MB"

internal fun platformDisplayName(platform: String, forSettings: Boolean = false): String =
    if (platform == "Other HTTPS") {
        if (forSettings) "Other websites" else "Web"
    } else {
        platform
    }

internal fun parseTimestampSeconds(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val seconds = if (':' in trimmed) {
        val parts = trimmed.split(':')
        if (parts.size !in 2..3 || parts.any { it.isBlank() || it.any { c -> !c.isDigit() } }) return null
        val nums = parts.map { it.toLongOrNull() ?: return null }
        when (nums.size) {
            2 -> {
                val (m, s) = nums
                if (s >= 60L) return null
                m * 60L + s
            }
            3 -> {
                val (h, m, s) = nums
                if (m >= 60L || s >= 60L) return null
                h * 3600L + m * 60L + s
            }
            else -> return null
        }
    } else {
        trimmed.toLongOrNull() ?: return null
    }
    return seconds.takeIf { it in 0L..86_400L }
}

/** Match the player's nearest-second clock while keeping a positive sub-second clip visible. */
internal fun mediaDurationLabel(ms: Long): String = if (ms in 1..499) formatTrimTime(ms)
    else formatDurationClock(ms / 1_000 + if (ms % 1_000 >= 500) 1 else 0)

internal fun formatDurationClock(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val h = safe / 3600L
    val m = (safe % 3600L) / 60L
    val s = safe % 60L
    val sec = s.toString().padStart(2, '0')
    return if (h > 0L) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
}

internal fun currentDefaultsDiffer(job: DownloadJob, current: DownloadOptions): Boolean {
    val resolvedFolder = if (job.audioOnly && current.destinationTreeUri == null) {
        "Music · Music/SnapTok"
    } else {
        current.destinationLabel
    }
    return job.qualityHeight != current.qualityHeight ||
        job.destinationTreeUri != current.destinationTreeUri ||
        job.destinationLabel != resolvedFolder ||
        job.unmetered != current.unmetered ||
        job.charging != current.charging ||
        job.maxSizeMb != current.maxSizeMb ||
        job.photoMode != current.photoMode ||
        job.slideSeconds != current.slideSeconds ||
        job.slideMusic != current.slideMusic ||
        job.container != current.container ||
        job.audioFormat != current.audioFormat ||
        job.subfolderMode != current.subfolderMode ||
        job.filenameTemplate != current.filenameTemplate ||
        job.embedMetadata != current.embedMetadata ||
        job.downloadSubtitles != current.downloadSubtitles ||
        job.useCookies != current.useCookies ||
        job.customArgs.trim() != current.customArgs.trim()
}

internal enum class DownloadRecoveryAction(val label: String) {
    WITHOUT_MUSIC("Retry without music"),
    RETRY("Retry"),
    CHOOSE_FOLDER("Change folder"),
    INCREASE_LIMIT("Increase limit"),
    UPDATE_ENGINE("Update engine & retry"),
    SIGN_IN_COOKIES("Sign in with cookies"),
    EDIT_FLAGS("Edit custom flags"),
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
        job.charging && job.unmetered -> "Queued · waiting for Wi-Fi and charging"
        job.charging -> "Queued · waiting for charging"
        job.unmetered -> "Queued · waiting for Wi-Fi"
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

internal fun capsuleSubtitle(job: DownloadJob): String = when {
    job.status == JobStatus.SAVED -> "Saved"
    job.status == JobStatus.DOWNLOADING && job.progress in 1..99 -> "${job.progress}%"
    else -> downloadStage(job)
}

/** What the card of a finished or running download offers. An entry left with only subtitles has nothing to play. */
internal fun capsuleAction(job: DownloadJob): String =
    if (job.status == JobStatus.SAVED && job.mediaUri != null) "Play" else "Details"

internal fun jobMediaType(job: DownloadJob): String = when {
    job.outputs().any { it.mimeType.startsWith("image/") } -> "Photos"
    job.audioOnly -> "Audio"
    else -> "Video"
}

internal fun saveCtaLabel(
    busy: Boolean,
    audio: Boolean,
    batch: Boolean,
    batchLinkCount: Int = 0,
    isPlaylist: Boolean = false,
    selectedCount: Int = 1,
    photoOnlyRoute: Boolean = false,
): String {
    if (busy) return "Adding to queue…"
    val effectiveAudio = audio && !photoOnlyRoute
    if (batch) {
        if (batchLinkCount <= 0) return if (effectiveAudio) "Download audio batch" else "Download batch"
        return if (effectiveAudio) {
            "Download $batchLinkCount audio ${if (batchLinkCount == 1) "track" else "tracks"}"
        } else {
            "Download $batchLinkCount ${if (batchLinkCount == 1) "link" else "links"}"
        }
    }
    if (isPlaylist && selectedCount > 0) {
        return if (effectiveAudio) {
            "Download $selectedCount audio ${if (selectedCount == 1) "track" else "tracks"}"
        } else {
            "Download $selectedCount ${if (selectedCount == 1) "item" else "items"}"
        }
    }
    if (selectedCount > 1) {
        return if (effectiveAudio) {
            "Download $selectedCount audio tracks"
        } else {
            "Download $selectedCount videos"
        }
    }
    if (effectiveAudio) return "Download audio"
    return "Download post"
}

internal fun activeSaveOverrideBadges(
    batch: Boolean,
    audio: Boolean,
    photoOnlyRoute: Boolean,
    qualityOverride: Int?,
    photoOverrideMode: String?,
): List<String> = buildList {
    val effectiveAudio = audio && !photoOnlyRoute
    if (batch) add("Batch")
    if (effectiveAudio) add("Audio")
    if (!effectiveAudio && qualityOverride != null && !(photoOnlyRoute && photoOverrideMode == "images")) {
        add(VideoQuality.label(qualityOverride))
    }
    if (!effectiveAudio && !batch && photoOverrideMode != null) {
        add(
            when (photoOverrideMode) {
                "slideshow" -> "Slideshow"
                "both" -> "Photos + slideshow"
                else -> "Photos"
            },
        )
    }
}

internal fun shareUrlSummary(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val path = uri.rawPath.orEmpty().trimEnd('/')
    val handle = Regex("/(@[A-Za-z0-9_][A-Za-z0-9._-]*)").find(path)?.groupValues?.get(1)
    val kind = when {
        VideoLink.isPlaylistUrl(url) -> "Playlist"
        usesPhotoPostRoute(url) -> "Photo post"
        "/reel/" in path || "/reels/" in path -> "Reel"
        "/shorts/" in path -> "Short"
        "/p/" in path && uri.host?.contains("instagram.com") == true -> "Post"
        else -> null
    }
    return listOfNotNull(handle, kind).joinToString(" · ").ifBlank {
        uri.host?.removePrefix("www.")?.let { host ->
            val tail = path.removePrefix("/").take(26)
            if (tail.isBlank()) host else "$host/$tail"
        }
    }
}

/** Null means nothing was chosen, so nothing may change. An empty name removes the items from their collections. */
internal fun bulkCollectionChoice(name: String, remove: Boolean): String? =
    if (remove) "" else name.trim().ifEmpty { null }

private fun keptFilesMessage(kept: Int) =
    if (kept == 1) "1 file was kept because another Library entry uses it."
    else "$kept files were kept because other Library entries use them."

internal fun singleDeleteMessage(files: Int, kept: Int): String = when {
    kept == 0 -> "File deleted"
    kept < files -> "Entry deleted. ${keptFilesMessage(kept)}"
    else -> "Entry removed. ${keptFilesMessage(kept)}"
}

/** [files] partial files were confirmed and [shared] of them kept; [others] files stay on the entry. */
internal fun partialDeleteMessage(files: Int, shared: Int, others: Int): String {
    if (others == 0) return singleDeleteMessage(files, shared)
    val deleted = files - shared
    return listOfNotNull(
        "$deleted partial ${if (deleted == 1) "file" else "files"} deleted.".takeIf { deleted > 0 },
        keptFilesMessage(shared).takeIf { shared > 0 },
        "This entry keeps its other ${if (others == 1) "file" else "files"}.",
    ).joinToString(" ")
}

internal fun bulkDeleteMessage(deleted: Int, changed: Int, failed: Int, keptFiles: Int): String {
    if (deleted == 0 && changed == 0) return "Could not delete selected files. Check folder access."
    return listOfNotNull(
        "$deleted ${if (deleted == 1) "item" else "items"} deleted.".takeIf { deleted > 0 },
        "$changed changed after you were asked, so ${if (changed == 1) "it was" else "they were"} kept.".takeIf { changed > 0 },
        keptFilesMessage(keptFiles).takeIf { keptFiles > 0 },
        "$failed could not be removed. Check folder access.".takeIf { failed > 0 },
    ).joinToString(" ")
}

internal fun canRetryDownload(job: DownloadJob): Boolean =
    (job.status == JobStatus.FAILED || job.status == JobStatus.CANCELLED) &&
        !job.requestKey.startsWith("export:") && !job.requestKey.startsWith("import:") && job.url != "snaptok:import"

/** Corrects recorded advice that no longer fits an entry whose files include any that are not partial. */
private fun keptFilesAdvice(message: String?, partialFilesLeft: Boolean): String? = when {
    message == null -> null
    // Older versions suggested this without knowing whether the files came from an earlier save.
    message.startsWith("The download failed and some published files could not be removed.") ->
        "The download failed and some files could not be removed. They may be from an earlier save. Restore folder access, then retry."
    !partialFilesLeft && message.startsWith("The download failed and some new files could not be removed.") ->
        "The download failed. Your earlier files were kept. Retry to download it again."
    else -> message
}

/** A copy of a failed or cancelled job holding only its media that can still be opened, or null if there is none. */
internal fun keptFiles(job: DownloadJob, isReadable: (String) -> Boolean): DownloadJob? {
    if (job.status != JobStatus.FAILED && job.status != JobStatus.CANCELLED) return null
    val readable = job.outputs().filter { output ->
        listOf("image/", "video/", "audio/").any(output.mimeType::startsWith) && isReadable(output.uri)
    }
    val first = readable.firstOrNull() ?: return null
    return job.copy(mediaUri = first.uri, outputsJson = encodeOutputs(readable))
}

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
    val unfinished = job.unfinishedOutputs().size
    if (!canRetryDownload(job)) {
        return DownloadRecovery(DownloadRecoveryAction.DELETE_PARTIAL.takeIf { unfinished > 0 }, message)
    }
    // The queue only changes a download's options once it has no files, so a plain retry is the one that always works here.
    if (hasPublishedOutputs) {
        if (unfinished > 0 && unfinished == job.outputs().size) return DownloadRecovery(DownloadRecoveryAction.DELETE_PARTIAL, message)
        return DownloadRecovery(DownloadRecoveryAction.RETRY, keptFilesAdvice(message, partialFilesLeft = unfinished > 0))
    }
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
                canIncrease -> "The media exceeds this download’s ${formatSizeLimitMb(job.maxSizeMb)} limit."
                else -> "The media exceeds SnapTok’s ${formatSizeLimitMb(MAX_RETRY_SIZE_MB)} limit."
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
        reason.startsWith("The source could not provide the video. Try updating the download engine") ->
            DownloadRecovery(DownloadRecoveryAction.UPDATE_ENGINE, message)
        reason.startsWith("This post requires login or is not publicly accessible.") ||
            reason.startsWith("The Cookies Vault encryption key was reset") ||
            reason.startsWith("The Cookies Vault could not be read.") ->
            DownloadRecovery(DownloadRecoveryAction.SIGN_IN_COOKIES, message)
        reason.startsWith("Custom extractor flags were rejected") ->
            DownloadRecovery(DownloadRecoveryAction.EDIT_FLAGS, message)
        reason.startsWith("This video is private, removed or unavailable.") ||
            reason.startsWith("Instagram could not resolve this share link.") ||
            reason.startsWith("The source blocked this request.") ||
            reason.startsWith("The source is limiting requests.") ||
            reason.startsWith("This post has no supported video or TikTok photo album.") ||
            reason.startsWith("This post has no supported video or photo album.") ||
            reason.startsWith("This post does not contain a downloadable video.") ||
            reason.startsWith("This file has audio but no video.") ||
            reason.startsWith("Live streams cannot be saved.") ->
            DownloadRecovery(DownloadRecoveryAction.OPEN_ORIGINAL, message)
        reason.startsWith("The source is temporarily unavailable.") ||
            reason.startsWith("The download stopped making progress.") ||
            reason.startsWith("The download was interrupted.") ||
            reason.startsWith("A secure HTTPS connection could not be verified.") ||
            reason.startsWith("Could not save the video. Check free storage,") ->
            DownloadRecovery(DownloadRecoveryAction.RETRY, message)
        else -> DownloadRecovery(null, message)
    }
}
