package app.snaptok.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

object DownloadDiagnostics {
    const val STALE_DAYS = 21L
    private val versionDate = Regex("^(\\d{4})\\.(\\d{2})\\.(\\d{2})")
    private val httpCode = Regex("""(?i)\bhttp(?: error)?[: \t]+([1-5]\d\d)\b""")

    /** Store only fixed categories and HTTP codes. Free-form provider messages can contain private data. */
    internal fun failureDetail(error: Throwable, retryable: Boolean): String {
        val category = when (error) {
            is ShareLinkException -> "Share redirect"
            is app.snaptok.download.StalledEngineException -> "Engine stalled"
            is app.snaptok.download.MediaVerificationException -> "Media verification"
            is app.snaptok.download.PhotoHttpException -> "Photo request"
            is app.snaptok.download.NativeExtractorException -> "Extraction"
            is java.net.SocketTimeoutException -> "Connection timeout"
            is java.net.UnknownHostException -> "Host lookup"
            is javax.net.ssl.SSLException -> "TLS"
            is java.io.FileNotFoundException -> "File access"
            is java.io.IOException -> "I/O"
            else -> "Processing"
        }
        val codes = httpCode.findAll(error.message.orEmpty()).map { it.groupValues[1] }.distinct().take(3).toList()
        return listOfNotNull(category, codes.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "HTTP "),
            if (retryable) "temporary" else "action needed").joinToString(" · ")
    }

    /** yt-dlp exits 0 when it skips a post, so its skip notice is the only clue to why no file exists. */
    fun skipReason(output: String): String? = when {
        "larger than max-filesize" in output -> "Video exceeds the selected file size limit"
        "does not pass filter" in output && "is_live" in output -> "Live streams are not supported"
        else -> null
    }

    /** Returns the age in whole days of a YYYY.MM.DD[.patch] engine release, or null if unknown. */
    fun ageDays(version: String?, today: LocalDate): Long? {
        val (y, m, d) = versionDate.find(version.orEmpty())?.destructured ?: return null
        val date = runCatching { LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }.getOrNull() ?: return null
        return ChronoUnit.DAYS.between(date, today).coerceAtLeast(0L)
    }

    /** yt-dlp versions are dates (2026.08.19); an old engine breaks when sites change. */
    fun isStale(version: String?, today: LocalDate): Boolean {
        val days = ageDays(version, today) ?: return false
        return days > STALE_DAYS
    }

    private val safeDetail = Regex(
        "(?:Share redirect|Engine stalled|Media verification|Photo request|Extraction|Connection timeout|" +
            "Host lookup|TLS|File access|I/O|Processing)(?: · HTTP [1-5][0-9]{2}(?:, [1-5][0-9]{2}){0,2})? · (?:temporary|action needed)",
    )

    /** Copy only structured diagnostic details. Old errors, links and paths stay on the device. */
    fun buildSafeReport(
        appVersion: String,
        versionCode: Int,
        engineVersion: String,
        apiLevel: Int,
        platform: String,
        status: String,
        diagnostic: String?,
        attempts: Int,
        usesCookies: Boolean,
    ): String = buildString {
        appendLine("SnapTok Diagnostics (Sanitized)")
        appendLine("App: $appVersion (build $versionCode) · Android API $apiLevel")
        appendLine("Engine: $engineVersion")
        appendLine("Platform: $platform · Status: $status · Attempts: $attempts")
        appendLine("Cookies: ${if (usesCookies) "enabled (domain-scoped)" else "off"}")
        diagnostic?.takeIf { safeDetail.matches(it) }?.let { appendLine("Failure: $it") }
    }.trim()
}
