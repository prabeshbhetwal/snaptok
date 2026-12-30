package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class DownloadDiagnosticsTest {
    @Test fun skippedPostsGetSpecificReasons() {
        assertEquals("Video exceeds the selected file size limit", DownloadDiagnostics.skipReason("[download] File is larger than max-filesize (2000 bytes > 1000 bytes). Aborting."))
        assertEquals("Live streams are not supported", DownloadDiagnostics.skipReason("[download] abc: Live now does not pass filter (!is_live), skipping .."))
        assertNull(DownloadDiagnostics.skipReason("[download] Destination: video.mp4"))
    }
    @Test fun skipReasonsMapToPermanentMessages() {
        val size = FailurePolicy.classify(IllegalStateException(DownloadDiagnostics.skipReason("larger than max-filesize")))
        assertTrue(size.message.contains("file size limit")); assertFalse(size.retryable)
        val live = FailurePolicy.classify(IllegalStateException(DownloadDiagnostics.skipReason("does not pass filter (!is_live)")))
        assertTrue(live.message.contains("Live")); assertFalse(live.retryable)
    }
    @Test fun engineAgeIsReadFromTheVersionDate() {
        val today = LocalDate.of(2026, 11, 18)
        assertEquals(18L, DownloadDiagnostics.ageDays("2026.10.31", today))
        assertFalse(DownloadDiagnostics.isStale("2026.10.31", today))
        assertTrue(DownloadDiagnostics.isStale("2026.10.20", today))
        assertTrue(DownloadDiagnostics.isStale("2026.08.19.232802", today))
        assertFalse(DownloadDiagnostics.isStale("nightly", today))
        assertFalse(DownloadDiagnostics.isStale(null, today))
    }
    @Test fun staleEngineAddsUpdateAdviceToExtractorFailures() {
        val error = IOException("Unable to extract webpage")
        assertFalse(FailurePolicy.classify(error).message.contains("days old"))
        assertTrue(FailurePolicy.classify(error, engineStale = true).message.contains("more than ${DownloadDiagnostics.STALE_DAYS} days old"))
        assertFalse(FailurePolicy.classify(IOException("Connection reset"), engineStale = true).message.contains("days old"))
    }
    @Test fun storedFailureDetailsKeepOnlyTheCategoryAndHttpStatus() {
        val failure = IOException("HTTP Error 503: https://example.org/private-name?secret=private /data/private")
        assertEquals("I/O · HTTP 503 · temporary", DownloadDiagnostics.failureDetail(failure, true))
        assertEquals("Host lookup · action needed",
            DownloadDiagnostics.failureDetail(java.net.UnknownHostException("hidden.example"), false))
    }

    @Test fun copiedReportContainsOnlyStructuredFailureDetails() {
        fun report(detail: String?) = DownloadDiagnostics.buildSafeReport(
            "2.2.0", 26, "2026.12.12", 35, "TikTok", "Failed", detail, 2, false,
        )
        val detail = DownloadDiagnostics.failureDetail(IOException("HTTP 403, HTTP 503, HTTP 504"), true)
        assertTrue(report(detail).contains("Failure: I/O · HTTP 403, 503, 504 · temporary"))
        assertTrue(report("Engine stalled · action needed").contains("Engine stalled"))
        for (untrusted in listOf("https://example.org/private?token=secret", "/data/private", "Cookie: private",
            "user input", "$detail\nprivate", "I/O · HTTP 999 · temporary")) {
            assertEquals(report(null), report(untrusted))
        }
    }
}
