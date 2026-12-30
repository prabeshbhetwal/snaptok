package app.snaptok.ui

import androidx.work.WorkInfo
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.DownloadOptions
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import app.snaptok.data.unfinishedOutputs
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadPresentationTest {
    private val job = DownloadJob("test", "https://www.tiktok.com/@test/video/1234567890")

    @Test fun cancelledExportUsesTheFinalReceiptIfPublicationAlreadyFinished() {
        val state = WorkInfo.State.CANCELLED
        val saved = job.copy(status = JobStatus.SAVED, destinationLabel = "Movies/Exports")
        assertEquals("Export saved · Movies/Exports", exportResultMessage(state, saved, null))
        assertEquals("Export cancelled.", exportResultMessage(state, null, null))
        val partial = job.copy(status = JobStatus.FAILED, error = "Check the partial file.")
        assertEquals(partial.error, exportResultMessage(state, partial, null))
        assertEquals("Source changed.", exportResultMessage(WorkInfo.State.FAILED, null, "Source changed."))
    }

    @Test fun displayedDurationRoundsLikeThePlayerWithoutChangingTrimTimes() {
        assertEquals("0:00.120", mediaDurationLabel(120))
        assertEquals("0:01", mediaDurationLabel(990))
        assertEquals("0:02", mediaDurationLabel(1999))
        assertEquals("1:00", mediaDurationLabel(59500))
        assertEquals("0:01.999", formatTrimTime(1999))
    }

    @Test fun stagesDistinguishAutomaticRetryFromVerifyingAndSaved() {
        assertEquals("Queued · waiting for Wi-Fi and charging", downloadStage(job.copy(charging = true, unmetered = true)))
        assertEquals("Queued · waiting for Wi-Fi", downloadStage(job.copy(unmetered = true)))
        assertEquals("Queued · waiting for charging", downloadStage(job.copy(charging = true)))
        assertEquals("Preparing download", downloadStage(job.copy(status = JobStatus.DOWNLOADING)))
        assertEquals("Downloading", downloadStage(job.copy(status = JobStatus.DOWNLOADING, progress = 50)))
        assertEquals("Finishing media", downloadStage(job.copy(status = JobStatus.DOWNLOADING, progress = 100)))
        assertEquals("Verifying and saving", downloadStage(job.copy(status = JobStatus.SAVING, progress = 100)))
        assertEquals("Saved", downloadStage(job.copy(status = JobStatus.SAVED)))

        val retrying = job.copy(status = JobStatus.RETRYING, error = "The source is temporarily unavailable. Try again later.")
        assertEquals("Retrying automatically", downloadStage(retrying))
        assertEquals(DownloadRecovery(null, "The source is temporarily unavailable."), downloadRecovery(retrying, false))
        assertTrue(activeDownload(retrying))
        assertFalse(activeDownload(job.copy(status = JobStatus.FAILED)))
    }

    @Test fun sizeAndFolderRecoveryTargetTheExistingDownload() {
        val tooLarge = job.copy(status = JobStatus.FAILED, maxSizeMb = 500,
            error = "The media exceeds your file size limit. Increase the limit in Settings, then choose Retry with current defaults from the video menu.")
        assertEquals(DownloadRecovery(DownloadRecoveryAction.INCREASE_LIMIT, "The media exceeds this download’s 500 MB limit."),
            downloadRecovery(tooLarge, false))
        assertEquals(DownloadRecoveryAction.OPEN_ORIGINAL, downloadRecovery(tooLarge.copy(maxSizeMb = MAX_RETRY_SIZE_MB), false).action)
        val photosTooLarge = tooLarge.copy(error = "The photo post exceeds the chosen size limit.")
        assertEquals(DownloadRecovery(DownloadRecoveryAction.INCREASE_LIMIT, "The photo post reached a download size limit."),
            downloadRecovery(photosTooLarge, false))
        val revoked = tooLarge.copy(error = "Folder access was revoked. Choose the folder again in Settings, then retry.")
        assertEquals(DownloadRecovery(DownloadRecoveryAction.CHOOSE_FOLDER, "Folder access was revoked."), downloadRecovery(revoked, false))
    }

    @Test fun knownAccessAndTemporaryErrorsOfferDifferentActions() {
        val failed = job.copy(status = JobStatus.FAILED)
        assertEquals(DownloadRecoveryAction.SIGN_IN_COOKIES, downloadRecovery(failed.copy(
            error = "This post requires login or is not publicly accessible. Open the original post to check it."), false).action)
        assertEquals(DownloadRecoveryAction.SIGN_IN_COOKIES, downloadRecovery(failed.copy(
            error = "The Cookies Vault encryption key was reset by Android. Open Cookies Vault to clear and re-import your cookies."), false).action)
        assertEquals(DownloadRecoveryAction.UPDATE_ENGINE, downloadRecovery(failed.copy(
            error = "The source could not provide the video. Try updating the download engine in SnapTok, then retry."), false).action)
        assertEquals(DownloadRecoveryAction.EDIT_FLAGS, downloadRecovery(failed.copy(
            error = "Custom extractor flags were rejected for safety. Update or clear them in Advanced settings."), false).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed.copy(
            error = "A secure HTTPS connection could not be verified. Check your device clock and network, then retry."), false).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed.copy(
            error = "The download was interrupted. Check your connection and retry."), false).action)
        val ambiguous = "No supported media was returned. The post may be live, unavailable or above the file size limit."
        assertEquals(DownloadRecovery(null, ambiguous), downloadRecovery(failed.copy(error = ambiguous), false))
    }

    @Test fun existingFilesOfferRetryButExportsNeverDo() {
        val failed = job.copy(status = JobStatus.FAILED, error = "The source is temporarily unavailable. Try again later.")
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed, true).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(job.copy(status = JobStatus.CANCELLED), true).action)
        // The queue refuses to change options while files exist, so these must not offer an action that cannot work.
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed.copy(
            error = "Folder access was revoked. Choose the folder again in Settings, then retry."), true).action)
        assertNull(downloadRecovery(failed.copy(requestKey = "export:fixture"), false).action)
        assertEquals(DownloadRecoveryAction.DELETE_PARTIAL, downloadRecovery(failed.copy(requestKey = "export:fixture", mediaUri = "content://media/1"), true).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(job.copy(status = JobStatus.CANCELLED), false).action)
    }

    @Test fun anXPostWithoutAVideoOffersToOpenTheOriginal() {
        val message = FailurePolicy.classify(java.io.IOException("ERROR: [twitter] 2051361508181856362: No video could be found in this tweet")).message
        assertEquals(DownloadRecovery(DownloadRecoveryAction.OPEN_ORIGINAL, message),
            downloadRecovery(job.copy(status = JobStatus.FAILED, error = message), false))
    }

    @Test fun onlyFailedRequestedSoundtracksOfferTheSilentRetry() {
        val detail = "The source is limiting soundtrack requests. Wait a while before requesting the soundtrack again."
        val failed = job.copy(status = JobStatus.FAILED, photoMode = "both", slideMusic = true,
            error = "$detail $RETRY_WITHOUT_MUSIC_GUIDANCE")
        assertEquals(DownloadRecovery(DownloadRecoveryAction.WITHOUT_MUSIC, detail), downloadRecovery(failed, false))
        assertEquals(DownloadRecoveryAction.WITHOUT_MUSIC,
            downloadRecovery(failed.copy(error = "This post has no accessible music. Choose Images, or turn off Include music."), false).action)
        assertNull(downloadRecovery(failed.copy(status = JobStatus.RETRYING), false).action)
        assertNull(downloadRecovery(failed.copy(slideMusic = false), false).action)
        assertNull(downloadRecovery(failed.copy(photoMode = "images"), false).action)
        assertEquals(DownloadRecoveryAction.OPEN_ORIGINAL,
            downloadRecovery(failed.copy(error = "The source blocked this request. Open the original post to check access."), false).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed, true).action)
    }

    private val oldCleanUpError = "The download failed and some published files could not be removed. Restore folder access, then choose Delete partial files."
    private val newCleanUpError = "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry."
    private fun output(id: Int, unfinished: Boolean = false) = MediaOutput("content://media/$id", "image/jpeg", "$id", unfinished)

    @Test fun onlyRetryableDownloadsOfferRetry() {
        val failed = job.copy(status = JobStatus.FAILED)
        assertTrue(canRetryDownload(failed))
        assertTrue(canRetryDownload(job.copy(status = JobStatus.CANCELLED)))
        assertFalse(canRetryDownload(job.copy(status = JobStatus.SAVED)))
        assertFalse(canRetryDownload(failed.copy(url = "snaptok:import")))
    }

    @Test fun onlyEntriesHoldingNothingButPartialFilesLeadWithDelete() {
        val failed = job.copy(status = JobStatus.FAILED, error = oldCleanUpError)
        val partial = failed.copy(outputsJson = encodeOutputs(listOf(output(1, unfinished = true))))
        // The recorded marks decide, whatever the last error or title says.
        for (row in listOf(partial, partial.copy(title = "Named"), partial.copy(error = "Could not save the video. Check free storage, then retry."),
            partial.copy(status = JobStatus.CANCELLED, error = null))) {
            assertEquals(DownloadRecovery(DownloadRecoveryAction.DELETE_PARTIAL, row.error), downloadRecovery(row, true))
            assertTrue("Retry must stay in the menu", canRetryDownload(row))
        }
    }

    @Test fun mixedEntriesLeadWithRetryAndNeverCallKeptFilesPartial() {
        val mixed = job.copy(status = JobStatus.FAILED, title = "Album",
            outputsJson = encodeOutputs(listOf(output(1), output(2, unfinished = true), output(3, unfinished = true))))
        assertEquals(DownloadRecovery(DownloadRecoveryAction.RETRY, newCleanUpError), downloadRecovery(mixed.copy(error = newCleanUpError), true))
        for (row in listOf(mixed.copy(error = oldCleanUpError), mixed.copy(status = JobStatus.CANCELLED))) {
            val recovery = downloadRecovery(row, true)
            assertEquals(DownloadRecoveryAction.RETRY, recovery.action)
            assertFalse(recovery.message.orEmpty().contains("partial", ignoreCase = true))
        }
        // Once the partial files are gone, the recorded error no longer describes the entry.
        val cleaned = mixed.copy(error = newCleanUpError, outputsJson = encodeOutputs(listOf(output(1))))
        assertEquals(DownloadRecovery(DownloadRecoveryAction.RETRY, "The download failed. Your earlier files were kept. Retry to download it again."),
            downloadRecovery(cleaned, true))
    }

    @Test fun aDownloadReallyTitledVideoIsNotOfferedAsPartial() {
        val named = job.copy(title = "Video", status = JobStatus.FAILED, error = oldCleanUpError, outputsJson = encodeOutputs(listOf(output(1))))
        assertTrue(named.unfinishedOutputs().isEmpty())
        val recovery = downloadRecovery(named, true)
        assertEquals(DownloadRecoveryAction.RETRY, recovery.action)
        assertFalse(recovery.message!!.contains("partial", ignoreCase = true))
        assertTrue(named.copy(status = JobStatus.SAVED, error = null).unfinishedOutputs().isEmpty())
    }

    @Test fun partialDeleteReportsWhatStays() {
        assertEquals("File deleted", partialDeleteMessage(files = 1, shared = 0, others = 0))
        assertEquals("1 partial file deleted. This entry keeps its other files.", partialDeleteMessage(files = 1, shared = 0, others = 2))
        assertEquals("2 partial files deleted. 1 file was kept because another Library entry uses it. This entry keeps its other file.",
            partialDeleteMessage(files = 3, shared = 1, others = 1))
        assertEquals("1 file was kept because another Library entry uses it. This entry keeps its other file.",
            partialDeleteMessage(files = 1, shared = 1, others = 1))
    }

    @Test fun originalsKeptAfterAFailedRepairAreNeverPartialFiles() {
        val originals = encodeOutputs(listOf(MediaOutput("content://media/1", "image/jpeg", "One"), MediaOutput("content://media/2", "image/jpeg", "Two")))
        val repair = job.copy(status = JobStatus.FAILED, title = "Three photos", outputsJson = originals)
        val rows = listOf(
            repair.copy(error = "The download failed and some new files could not be removed. Your earlier files were kept. Restore folder access, then retry."),
            repair.copy(error = "Could not save the video. Check free storage, then retry."),
            // Recorded by versions that removed earlier files before publishing.
            repair.copy(error = "The download failed and some published files could not be removed. Restore folder access, then choose Delete partial files."),
        )
        rows.forEach { row ->
            val recovery = downloadRecovery(row, true)
            assertEquals(row.error, DownloadRecoveryAction.RETRY, recovery.action)
            assertTrue(row.error, row.unfinishedOutputs().isEmpty())
            assertFalse(row.error, recovery.message!!.contains("partial files"))
        }
    }

    @Test fun bulkDeleteReportsWhatWasKept() {
        assertEquals("1 item deleted.", bulkDeleteMessage(deleted = 1, changed = 0, failed = 0, keptFiles = 0))
        assertEquals("2 items deleted. 1 changed after you were asked, so it was kept.", bulkDeleteMessage(deleted = 2, changed = 1, failed = 0, keptFiles = 0))
        assertEquals("2 changed after you were asked, so they were kept. 1 could not be removed. Check folder access.",
            bulkDeleteMessage(deleted = 0, changed = 2, failed = 1, keptFiles = 0))
        assertEquals("Could not delete selected files. Check folder access.", bulkDeleteMessage(deleted = 0, changed = 0, failed = 3, keptFiles = 0))
    }

    @Test fun deleteMessagesSayWhenSharedFilesWereKept() {
        assertEquals("File deleted", singleDeleteMessage(files = 1, kept = 0))
        assertEquals("Entry removed. 1 file was kept because another Library entry uses it.", singleDeleteMessage(files = 1, kept = 1))
        assertEquals("Entry deleted. 2 files were kept because other Library entries use them.", singleDeleteMessage(files = 3, kept = 2))
        assertEquals("2 items deleted. 1 file was kept because another Library entry uses it.",
            bulkDeleteMessage(deleted = 2, changed = 0, failed = 0, keptFiles = 1))
    }

    @Test fun keptFilesHoldOnlyMediaThatStillOpens() {
        val outputs = listOf(
            MediaOutput("content://gone", "image/jpeg", "1.jpg"),
            MediaOutput("content://kept", "image/jpeg", "2.jpg"),
            MediaOutput("content://subtitle", "application/x-subrip", "2.srt"),
        )
        val failed = job.copy(status = JobStatus.FAILED, outputsJson = encodeOutputs(outputs))
        val kept = keptFiles(failed) { it != "content://gone" }!!
        assertEquals("content://kept", kept.mediaUri)
        assertEquals(listOf(outputs[1]), kept.outputs())
        assertNotNull(keptFiles(failed.copy(status = JobStatus.CANCELLED)) { true })
        assertNull(keptFiles(failed) { false })
        assertNull(keptFiles(failed.copy(status = JobStatus.QUEUED)) { true })
        assertNull(keptFiles(job.copy(status = JobStatus.FAILED)) { true })
    }

    @Test fun bulkCollectionChangesNothingWithoutAChoice() {
        assertNull(bulkCollectionChoice("", remove = false))
        assertNull(bulkCollectionChoice("   ", remove = false))
        assertEquals("Learning", bulkCollectionChoice(" Learning ", remove = false))
        assertEquals("", bulkCollectionChoice("", remove = true))
    }

    @Test fun openableOriginalUrlAcceptsPublicHttpLinksOnly() {
        assertEquals("https://www.tiktok.com/@test/video/1234567890", openableOriginalUrl(job.url))
        assertNull(openableOriginalUrl("snaptok:import"))
        assertNull(openableOriginalUrl("javascript:alert(1)"))
        assertNull(openableOriginalUrl("file:///etc/passwd"))
    }

    @Test fun sizeLimitsPlatformNamesTimestampsAndDefaultDiffFormatCleanly() {
        assertEquals("500 MB", formatSizeLimitMb(500))
        assertEquals("1 GB", formatSizeLimitMb(1024))
        assertEquals("2 GB", formatSizeLimitMb(2048))
        assertEquals("4 GB", formatSizeLimitMb(4096))

        assertEquals("Web", platformDisplayName("Other HTTPS"))
        assertEquals("Other websites", platformDisplayName("Other HTTPS", forSettings = true))
        assertEquals("TikTok", platformDisplayName("TikTok"))

        assertEquals(0L, parseTimestampSeconds("0"))
        assertEquals(30L, parseTimestampSeconds("0:30"))
        assertEquals(90L, parseTimestampSeconds("1:30"))
        assertEquals(3661L, parseTimestampSeconds("1:01:01"))
        assertNull(parseTimestampSeconds("1:60"))
        assertNull(parseTimestampSeconds("-5"))
        assertEquals("1:30", formatDurationClock(90L))
        assertEquals("1:01:01", formatDurationClock(3661L))

        val defaults = DownloadOptions()
        assertFalse(currentDefaultsDiffer(job, defaults))
        assertTrue(currentDefaultsDiffer(job, defaults.copy(qualityHeight = 720)))
        assertTrue(currentDefaultsDiffer(job.copy(audioOnly = true, destinationLabel = "Music · Music/SnapTok"), defaults.copy(unmetered = true)))
    }

    @Test fun dynamicSaveCtaOverrideBadgesShareSummaryAndMediaTypesBehaveCleanly() {
        assertEquals("Adding to queue…", saveCtaLabel(busy = true, audio = false, batch = false))
        assertEquals("Download post", saveCtaLabel(busy = false, audio = false, batch = false))
        assertEquals("Download audio", saveCtaLabel(busy = false, audio = true, batch = false))
        assertEquals("Download post", saveCtaLabel(busy = false, audio = true, batch = false, photoOnlyRoute = true))
        assertEquals("Download 12 items", saveCtaLabel(busy = false, audio = false, batch = false, isPlaylist = true, selectedCount = 12))
        assertEquals("Download 1 item", saveCtaLabel(busy = false, audio = false, batch = false, isPlaylist = true, selectedCount = 1))
        assertEquals("Download 4 audio tracks", saveCtaLabel(busy = false, audio = true, batch = false, isPlaylist = true, selectedCount = 4))
        assertEquals("Download 3 videos", saveCtaLabel(busy = false, audio = false, batch = false, selectedCount = 3))
        assertEquals("Download 7 links", saveCtaLabel(busy = false, audio = false, batch = true, batchLinkCount = 7))
        assertEquals("Download batch", saveCtaLabel(busy = false, audio = false, batch = true, batchLinkCount = 0))

        assertEquals(
            listOf("Audio"),
            activeSaveOverrideBadges(batch = false, audio = true, photoOnlyRoute = false, qualityOverride = 720, photoOverrideMode = "slideshow"),
        )
        assertEquals(
            listOf("720p", "Slideshow"),
            activeSaveOverrideBadges(batch = false, audio = false, photoOnlyRoute = true, qualityOverride = 720, photoOverrideMode = "slideshow"),
        )
        assertEquals(
            listOf("Photos"),
            activeSaveOverrideBadges(batch = false, audio = true, photoOnlyRoute = true, qualityOverride = 720, photoOverrideMode = "images"),
        )

        assertEquals("@kaito · Photo post", shareUrlSummary("https://www.tiktok.com/@kaito/photo/1234567890"))
        assertEquals("Playlist", shareUrlSummary("https://www.youtube.com/playlist?list=PL123456789012"))
        assertEquals("Reel", shareUrlSummary("https://www.instagram.com/reel/abc123/"))

        assertEquals("42%", capsuleSubtitle(job.copy(status = JobStatus.DOWNLOADING, progress = 42)))
        assertEquals("Saved", capsuleSubtitle(job.copy(status = JobStatus.SAVED)))
        assertEquals("Play", capsuleAction(job.copy(status = JobStatus.SAVED, mediaUri = "content://media/1")))
        assertEquals("Only subtitles are left", "Details", capsuleAction(job.copy(status = JobStatus.SAVED, mediaUri = null,
            outputsJson = encodeOutputs(listOf(MediaOutput("content://media/2", "application/x-subrip", "Clip (SRT)"))))))
        assertEquals("Details", capsuleAction(job.copy(status = JobStatus.DOWNLOADING, progress = 42)))
        assertEquals("Preparing download", capsuleSubtitle(job.copy(status = JobStatus.DOWNLOADING, progress = 0)))

        assertEquals("Video", jobMediaType(job))
        assertEquals("Audio", jobMediaType(job.copy(audioOnly = true)))
        assertEquals(
            "Photos",
            jobMediaType(job.copy(outputsJson = encodeOutputs(listOf(MediaOutput("content://1", "image/jpeg", "1.jpg"))))),
        )
    }
}
