package app.snaptok.core

import java.net.URI
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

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

    private val sensitiveQueryKeys = setOf(
        "token", "access_token", "refresh_token", "id_token", "auth", "auth_token", "sig", "signature",
        "key", "api_key", "apikey", "secret", "password", "passwd", "pass", "session", "sessionid",
        "sid", "cookie", "cookies", "jwt", "oauth", "oauth_token", "x-amz-signature",
        "x-amz-credential", "x-amz-security-token", "policy", "key-pair-id", "expires", "hdnea",
    )
    private val authHeaderRegex = Regex(
        "(?im)^(\\s*(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-auth-token)\\s*:\\s*)(.+)$"
    )
    private val bearerRegex = Regex("(?i)\\b(Bearer|Basic|Token)\\s+[A-Za-z0-9._~+/=-]{6,}")
    private val userInfoUrlRegex = Regex("(https?://)([^/\\s:@]+(?::[^/\\s@]+)?@)", RegexOption.IGNORE_CASE)
    private val localPathRegex = Regex(
        "(?:file://|content://|/(?:data|storage|sdcard|mnt|proc|cache|tmp|var|system|vendor)/)[^\\s\"'<>]+"
    )
    private val cookieLineRegex = Regex("(?m)^(?:#HttpOnly_)?\\.?[A-Za-z0-9.-]+\\t(?:TRUE|FALSE)\\t\\S+\\t(?:TRUE|FALSE)\\t\\d+\\t[^\\t\\n]+\\t[^\\t\\n]+$", RegexOption.IGNORE_CASE)
    private val urlWithQueryRegex = Regex("https?://[^\\s\"'<>]+\\?[^\\s\"'<>#]+", RegexOption.IGNORE_CASE)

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

    /**
     * Strips cookies, auth headers, bearer tokens, URL credentials, secret query parameters,
     * and local Android filesystem paths before any diagnostic text is copied or shared.
     */
    fun sanitize(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = cookieLineRegex.replace(text, "[COOKIE_REDACTED]")
        text = authHeaderRegex.replace(text) { "${it.groupValues[1]}[REDACTED]" }
        text = bearerRegex.replace(text) { "${it.groupValues[1]} [REDACTED]" }
        text = urlWithQueryRegex.replace(text) { match -> redactUrlQuery(match.value) }
        text = userInfoUrlRegex.replace(text) { "${it.groupValues[1]}[CREDENTIALS_REDACTED]@" }
        text = localPathRegex.replace(text, "[PATH_REDACTED]")
        return text
    }

    fun redactUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val queryRedacted = redactUrlQuery(trimmed)
        return userInfoUrlRegex.replace(queryRedacted) { "${it.groupValues[1]}[CREDENTIALS_REDACTED]@" }
    }

    private fun redactUrlQuery(rawUrl: String): String {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return "[URL_REDACTED]"
        val query = uri.rawQuery ?: return rawUrl
        val safePairs = query.split('&').filter { it.isNotBlank() }.map { pair ->
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            val isSecret = key in sensitiveQueryKeys ||
                key.contains("token") ||
                key.contains("secret") ||
                key.contains("sig") ||
                key.contains("auth") ||
                key.contains("key") ||
                key.contains("pass") ||
                key.contains("cookie") ||
                key.contains("session")
            if (isSecret) "${pair.substringBefore('=')}=[REDACTED]" else pair
        }
        val base = rawUrl.substringBefore('?')
        return if (safePairs.isEmpty()) base else "$base?${safePairs.joinToString("&")}"
    }

    fun buildSafeReport(
        appVersion: String,
        versionCode: Int,
        engineVersion: String,
        apiLevel: Int,
        platform: String,
        status: String,
        url: String,
        error: String?,
        attempts: Int,
        usesCookies: Boolean,
    ): String = buildString {
        appendLine("SnapTok Diagnostics (Sanitized)")
        appendLine("App: $appVersion (build $versionCode) · Android API $apiLevel")
        appendLine("Engine: $engineVersion")
        appendLine("Platform: $platform · Status: $status · Attempts: $attempts")
        appendLine("Cookies: ${if (usesCookies) "enabled (domain-scoped)" else "off"}")
        appendLine("Link: ${redactUrl(url)}")
        error?.takeIf { it.isNotBlank() }?.let {
            appendLine("Error: ${sanitize(it)}")
        }
    }.trim()
}
