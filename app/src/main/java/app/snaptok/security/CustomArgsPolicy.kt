package app.snaptok.security

/**
 * Validates optional user-supplied yt-dlp arguments before passing them to the native extractor.
 *
 * Security invariants:
 * - No command execution, plugins, external configs, or post-processor injection.
 * - No arbitrary filesystem reads/writes, output overrides, archives, or batch files.
 * - No credential/cookie/netrc flags (cookies are managed solely by [CookieVault]).
 * - No external binaries, JS runtime overrides, or alternative downloaders.
 * - No positional URLs or argument terminators (`--`) that could override the validated target URL.
 */
object CustomArgsPolicy {
    const val MAX_LENGTH = 1024
    const val MAX_TOKENS = 24

    sealed interface Result {
        data class Valid(val tokens: List<String>) : Result
        data class Rejected(val reason: String) : Result
    }

    private val blockedLongFlags = setOf(
        // Execution, plugins, configs, aliases
        "--exec",
        "--exec-before-download",
        "--no-exec",
        "--use-postprocessor",
        "--plugin-dirs",
        "--no-plugin-dirs",
        "--config-locations",
        "--config-location",
        "--ignore-config",
        "--no-config",
        "--alias",
        // Filesystem, output paths, batch/archive, info-json
        "--output",
        "--paths",
        "--cache-dir",
        "--rm-cache-dir",
        "--print-to-file",
        "--write-info-json",
        "--no-write-info-json",
        "--load-info-json",
        "--write-playlist-metafiles",
        "--no-write-playlist-metafiles",
        "--write-description",
        "--write-comments",
        "--write-link",
        "--write-url-link",
        "--write-webloc-link",
        "--write-desktop-link",
        "--write-pages",
        "--dump-pages",
        "--save-pages",
        "--download-archive",
        "--batch-file",
        "--write-thumbnail",
        "--write-all-thumbnails",
        "--embed-thumbnail",
        // Credentials, cookies, netrc, client certs
        "--cookies",
        "--cookies-from-browser",
        "--netrc",
        "--netrc-location",
        "--netrc-cmd",
        "--username",
        "--password",
        "--twofactor",
        "--video-password",
        "--ap-mso",
        "--ap-username",
        "--ap-password",
        "--client-certificate",
        "--client-certificate-key",
        "--client-certificate-password",
        // External tools, runtimes, self-update
        "--ffmpeg-location",
        "--js-runtimes",
        "--no-js-runtimes",
        "--downloader",
        "--external-downloader",
        "--downloader-args",
        "--external-downloader-args",
        "--update",
        "--update-to",
        // SnapTok managed media / staging / progress contracts
        "--format",
        "--merge-output-format",
        "--remux-video",
        "--recode-video",
        "--extract-audio",
        "--audio-format",
        "--max-filesize",
        "--yes-playlist",
        "--no-playlist",
        "--playlist-items",
        "--dump-json",
        "--dump-single-json",
        "--simulate",
        "--skip-download",
        "--get-url",
        "--print",
        "--color",
        "--newline",
        "--no-newline",
        "--progress-template",
    )

    private val blockedShortFlags = setOf(
        "-o", "-P", "-a", "-n", "-u", "-p", "-2", "-U", "-f", "-x", "-I", "-j", "-J", "-s", "-O"
    )

    private val blockedPrefixes = listOf(
        "--exec",
        "--cookies",
        "--netrc",
        "--config",
        "--plugin",
        "--external-downloader",
        "--client-certificate",
        "--ap-",
        "--write-link",
    )

    fun parse(raw: String): Result {
        if (raw.isBlank()) return Result.Valid(emptyList())
        if (raw.length > MAX_LENGTH) {
            return Result.Rejected("Custom arguments must be $MAX_LENGTH characters or fewer.")
        }
        if (raw.any { it == '\u0000' || it == '\r' || it == '\n' || (it.code < 0x20 && it != '\t') }) {
            return Result.Rejected("Custom arguments cannot contain line breaks or control characters.")
        }

        val tokens = tokenize(raw) ?: return Result.Rejected("Close all quotation marks in custom arguments.")
        if (tokens.isEmpty()) return Result.Valid(emptyList())
        if (tokens.size > MAX_TOKENS) {
            return Result.Rejected("Custom arguments are limited to $MAX_TOKENS tokens.")
        }

        var expectOptionalValue = false
        for ((index, token) in tokens.withIndex()) {
            if (token == "-" || token == "--") {
                return Result.Rejected("Standalone '$token' is not permitted in custom arguments.")
            }
            if (token.startsWith("-")) {
                val hasInlineValue = '=' in token
                val flagName = token.substringBefore('=').lowercase()

                if (!flagName.startsWith("--")) {
                    // Reject grouped short flags (e.g. -xo) so blocked flags cannot be smuggled.
                    if (flagName.length != 2) {
                        return Result.Rejected("Use separate flags instead of combined short flags ('$flagName').")
                    }
                    if (token.substringBefore('=') in blockedShortFlags || flagName in blockedShortFlags) {
                        return Result.Rejected("Flag '${token.substringBefore('=')}' is blocked for safety or managed by SnapTok.")
                    }
                } else {
                    if (flagName in blockedLongFlags || blockedPrefixes.any { flagName.startsWith(it) }) {
                        return Result.Rejected("Flag '$flagName' is blocked for safety or managed by SnapTok.")
                    }
                }
                expectOptionalValue = !hasInlineValue
            } else {
                if (index == 0 || !expectOptionalValue) {
                    return Result.Rejected("Unexpected positional argument '$token'. Only option flags and their values are allowed.")
                }
                if (looksLikeLocalPathOrFileUri(token)) {
                    return Result.Rejected("Local file paths ('$token') are not allowed in custom arguments.")
                }
                expectOptionalValue = false
            }
        }
        return Result.Valid(tokens)
    }

    private fun looksLikeLocalPathOrFileUri(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("file://") ||
            lower.startsWith("content://") ||
            lower.startsWith("/data/") ||
            lower.startsWith("/proc/") ||
            lower.startsWith("/sdcard/") ||
            lower.startsWith("/storage/")
    }

    private fun tokenize(input: String): List<String>? {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var hasToken = false

        for (ch in input) {
            if (escaped) {
                current.append(ch)
                escaped = false
                hasToken = true
                continue
            }
            when {
                inSingle -> {
                    if (ch == '\'') inSingle = false else current.append(ch)
                    hasToken = true
                }
                inDouble -> {
                    when (ch) {
                        '"' -> inDouble = false
                        '\\' -> escaped = true
                        else -> current.append(ch)
                    }
                    hasToken = true
                }
                else -> when (ch) {
                    ' ', '\t' -> {
                        if (hasToken) {
                            out += current.toString()
                            current.clear()
                            hasToken = false
                        }
                    }
                    '\'' -> {
                        inSingle = true
                        hasToken = true
                    }
                    '"' -> {
                        inDouble = true
                        hasToken = true
                    }
                    '\\' -> {
                        escaped = true
                        hasToken = true
                    }
                    else -> {
                        current.append(ch)
                        hasToken = true
                    }
                }
            }
        }
        if (inSingle || inDouble || escaped) return null
        if (hasToken) out += current.toString()
        return out
    }
}
