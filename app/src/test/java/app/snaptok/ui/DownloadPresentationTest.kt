package app.snaptok.ui

import app.snaptok.core.PublicPreviewPolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.download.RETRY_WITHOUT_MUSIC_GUIDANCE
import org.junit.Assert.*
import org.junit.Test

class DownloadPresentationTest {
    private val job = DownloadJob("test", "https://www.tiktok.com/@test/video/1234567890")

    @Test fun stagesDistinguishAutomaticRetryFromVerifyingAndSaved() {
        assertEquals("Queued · unmetered network and charging required", downloadStage(job.copy(charging = true, unmetered = true)))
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
        assertEquals(DownloadRecoveryAction.OPEN_ORIGINAL, downloadRecovery(failed.copy(
            error = "This post requires login or is not publicly accessible. Open the original post to check it."), false).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(failed.copy(
            error = "The download was interrupted. Check your connection and retry."), false).action)
        val ambiguous = "No supported media was returned. The post may be live, unavailable or above the file size limit."
        assertEquals(DownloadRecovery(null, ambiguous), downloadRecovery(failed.copy(error = ambiguous), false))
    }

    @Test fun partialOutputsAndExportsNeverOfferDownloadRetry() {
        val failed = job.copy(status = JobStatus.FAILED, error = "The source is temporarily unavailable. Try again later.")
        assertEquals(DownloadRecoveryAction.DELETE_PARTIAL, downloadRecovery(failed, true).action)
        assertNull(downloadRecovery(failed.copy(requestKey = "export:fixture"), false).action)
        assertEquals(DownloadRecoveryAction.DELETE_PARTIAL, downloadRecovery(failed.copy(requestKey = "export:fixture"), true).action)
        assertEquals(DownloadRecoveryAction.RETRY, downloadRecovery(job.copy(status = JobStatus.CANCELLED), false).action)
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
        assertEquals(DownloadRecoveryAction.DELETE_PARTIAL, downloadRecovery(failed, true).action)
    }

    @Test fun publicPreviewOffersManualSourceAndRetainsImportCleanup() {
        val failed = job.copy(status = JobStatus.FAILED, error = "The download was interrupted. Check your connection and retry.")
        assertEquals(DownloadRecovery(DownloadRecoveryAction.OPEN_ORIGINAL, PublicPreviewPolicy.IMPORT_FROM_SOURCE),
            downloadRecovery(failed, false, publicPreview = true))
        val imported = failed.copy(url = "snaptok:import", requestKey = "import:fixture", error = PublicPreviewPolicy.IMPORT_INTERRUPTED)
        assertEquals(DownloadRecovery(null, PublicPreviewPolicy.IMPORT_INTERRUPTED), downloadRecovery(imported, false, publicPreview = true))
        assertEquals(DownloadRecoveryAction.DELETE_PARTIAL, downloadRecovery(imported, true, publicPreview = true).action)
    }
}
