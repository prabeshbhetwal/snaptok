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

    @Test fun sanitizesCookiesHeadersTokensUrlsAndPaths() {
        val raw = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretpayload
            Cookie: sessionid=super_secret_cookie
            .tiktok.com	TRUE	/	TRUE	1893456000	sessionid	netscape_secret_val
            Request failed: https://alice:hunter2@media.example.org/watch?v=123&token=tok_live_999&sig=abc123&hd=1
            Temp file: /data/user/0/app.snaptok/cache/vault-tmp/c-1234.txt
        """.trimIndent()
        val clean = DownloadDiagnostics.sanitize(raw)
        assertFalse(clean.contains("secretpayload"))
        assertFalse(clean.contains("super_secret_cookie"))
        assertFalse(clean.contains("netscape_secret_val"))
        assertFalse(clean.contains("hunter2"))
        assertFalse(clean.contains("tok_live_999"))
        assertFalse(clean.contains("abc123"))
        assertFalse(clean.contains("vault-tmp"))
        assertTrue(clean.contains("hd=1"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue(clean.contains("[PATH_REDACTED]"))
    }
}
