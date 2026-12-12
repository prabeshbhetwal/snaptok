package app.snaptok.security

import java.util.Locale

/**
 * Validates optional user-supplied yt-dlp arguments using a strict exact-name allowlist
 * with per-flag arity and typed value validation before passing them to the native extractor.
 *
 * Security invariants:
 * - Exact-name allowlist prevents Python `optparse` prefix-abbreviation bypasses (e.g. `--outp`, `--use-postp`).
 * - Per-flag arity prevents boolean-flag positional URL smuggling (e.g. `--geo-bypass http://127.0.0.1/...`).
 * - Both inline (`--flag=value`) and separate-token values pass strict typed validators (no paths, URLs, proxies, or headers).
 * - Disallows TLS weakening (`--no-check-certificates`), proxies (`--proxy`), FFmpeg injection (`--ppa`),
 *   credential flags (`--cookies`, `--add-header`), and SnapTok-managed media/contract overrides.
 */
object CustomArgsPolicy {
    const val MAX_LENGTH = 512
    const val MAX_TOKENS = 20

    sealed interface Result {
        data class Valid(val tokens: List<String>) : Result
        data class Rejected(val reason: String) : Result
    }

    data class SafePreset(
        val id: String,
        val label: String,
        val detail: String,
        val tokens: List<String>,
    )

    val PRESETS: List<SafePreset> = listOf(
        SafePreset(
            id = "sponsorblock",
            label = "Skip sponsors",
            detail = "Removes SponsorBlock sponsor and intro segments where available.",
            tokens = listOf("--sponsorblock-remove", "sponsor,intro"),
        ),
        SafePreset(
            id = "limit-rate",
            label = "Cap speed 5 MB/s",
            detail = "Limits transfer speed to stay gentle on shared networks.",
            tokens = listOf("--limit-rate", "5M"),
        ),
        SafePreset(
            id = "ipv4",
            label = "IPv4 only",
            detail = "Forces IPv4 connections when IPv6 routing is unstable.",
            tokens = listOf("--force-ipv4"),
        ),
        SafePreset(
            id = "chapters",
            label = "Embed chapters",
            detail = "Writes chapter markers into the saved file without re-encoding.",
            tokens = listOf("--embed-chapters"),
        ),
        SafePreset(
            id = "geo-bypass",
            label = "Geo bypass",
            detail = "Sends a non-identifying forwarded header when a site checks region.",
            tokens = listOf("--geo-bypass"),
        ),
        SafePreset(
            id = "gentle-delay",
            label = "Gentle request delay",
            detail = "Adds a 2-second pause between requests to reduce rate-limiting.",
            tokens = listOf("--sleep-requests", "2"),
        ),
    )

    private enum class Arity { NONE, ONE }

    private data class FlagSpec(
        val canonical: String,
        val arity: Arity,
        val valueDescription: String = "",
        val validateValue: (String) -> Boolean = { false },
    )

    private val sponsorBlockRegex = Regex("^[A-Za-z0-9,_-]{1,128}$")
    private val rateRegex = Regex("^[0-9]{1,5}(?:\\.[0-9]{1,2})?[kKmMgG]?$")
    private val countryRegex = Regex("^[A-Za-z]{2}$")
    private val sleepSecondsRegex = Regex("^[0-9]{1,2}(?:\\.[0-9]{1,2})?$")

    private fun boundedInt(value: String, range: IntRange): Boolean =
        value.toIntOrNull()?.let { it in range } == true

    private fun boundedSleep(value: String, maxSeconds: Double): Boolean {
        if (!sleepSecondsRegex.matches(value)) return false
        val parsed = value.toDoubleOrNull() ?: return false
        return parsed in 0.0..maxSeconds
    }

    private fun isSafeRate(value: String): Boolean {
        if (!rateRegex.matches(value)) return false
        val numeric = value.trimEnd('k', 'K', 'm', 'M', 'g', 'G').toDoubleOrNull() ?: return false
        return numeric > 0.0
    }

    private val allowedLongFlags: Map<String, FlagSpec> = listOf(
        FlagSpec("--sponsorblock-remove", Arity.ONE, "comma-separated SponsorBlock categories", sponsorBlockRegex::matches),
        FlagSpec("--sponsorblock-mark", Arity.ONE, "comma-separated SponsorBlock categories", sponsorBlockRegex::matches),
        FlagSpec("--limit-rate", Arity.ONE, "a transfer rate such as 5M or 500K", ::isSafeRate),
        FlagSpec("--force-ipv4", Arity.NONE),
        FlagSpec("--force-ipv6", Arity.NONE),
        FlagSpec("--geo-bypass", Arity.NONE),
        FlagSpec("--no-geo-bypass", Arity.NONE),
        FlagSpec("--geo-bypass-country", Arity.ONE, "a two-letter country code (e.g. US)", countryRegex::matches),
        FlagSpec("--embed-chapters", Arity.NONE),
        FlagSpec("--no-embed-chapters", Arity.NONE),
        FlagSpec("--prefer-free-formats", Arity.NONE),
        FlagSpec("--no-check-formats", Arity.NONE),
        FlagSpec("--sleep-requests", Arity.ONE, "seconds between 0 and 30") { boundedSleep(it, 30.0) },
        FlagSpec("--sleep-interval", Arity.ONE, "seconds between 0 and 60") { boundedSleep(it, 60.0) },
        FlagSpec("--max-sleep-interval", Arity.ONE, "seconds between 0 and 60") { boundedSleep(it, 60.0) },
        FlagSpec("--concurrent-fragments", Arity.ONE, "an integer between 1 and 4") { boundedInt(it, 1..4) },
        FlagSpec("--retries", Arity.ONE, "an integer between 0 and 5") { boundedInt(it, 0..5) },
        FlagSpec("--fragment-retries", Arity.ONE, "an integer between 0 and 5") { boundedInt(it, 0..5) },
        FlagSpec("--socket-timeout", Arity.ONE, "seconds between 5 and 60") { boundedInt(it, 5..60) },
    ).associateBy { it.canonical }

    private val allowedShortFlags: Map<String, FlagSpec> = mapOf(
        "-r" to allowedLongFlags.getValue("--limit-rate"),
        "-4" to allowedLongFlags.getValue("--force-ipv4"),
        "-6" to allowedLongFlags.getValue("--force-ipv6"),
        "-N" to allowedLongFlags.getValue("--concurrent-fragments"),
        "-R" to allowedLongFlags.getValue("--retries"),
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

        val canonicalOut = mutableListOf<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token == "-" || token == "--") {
                return Result.Rejected("Standalone '$token' is not permitted in custom arguments.")
            }
            if (!token.startsWith("-")) {
                return Result.Rejected("Unexpected positional argument '$token'. Only allowlisted option flags and their values are permitted.")
            }

            val eqIndex = token.indexOf('=')
            val rawName = if (eqIndex >= 0) token.substring(0, eqIndex) else token
            val inlineValue = if (eqIndex >= 0) token.substring(eqIndex + 1) else null

            val spec = if (rawName.startsWith("--")) {
                allowedLongFlags[rawName.lowercase(Locale.ROOT)]
            } else {
                if (rawName.length != 2) {
                    return Result.Rejected("Combined or unknown short flag '$rawName' is not permitted.")
                }
                allowedShortFlags[rawName]
            } ?: return Result.Rejected(rejectionReason(rawName))

            when (spec.arity) {
                Arity.NONE -> {
                    if (inlineValue != null) {
                        return Result.Rejected("Flag '${spec.canonical}' does not take a value.")
                    }
                    if (index + 1 < tokens.size && !tokens[index + 1].startsWith("-")) {
                        return Result.Rejected(
                            "Flag '${spec.canonical}' does not take a value; unexpected positional argument '${tokens[index + 1]}'."
                        )
                    }
                    canonicalOut += spec.canonical
                    index += 1
                }
                Arity.ONE -> {
                    val value = if (inlineValue != null) {
                        index += 1
                        inlineValue
                    } else {
                        if (index + 1 >= tokens.size) {
                            return Result.Rejected("Flag '${spec.canonical}' requires a value (${spec.valueDescription}).")
                        }
                        val next = tokens[index + 1]
                        if (next.startsWith("-")) {
                            return Result.Rejected("Flag '${spec.canonical}' requires a value (${spec.valueDescription}).")
                        }
                        index += 2
                        next
                    }
                    if (value.isBlank() || looksUnsafeValue(value) || !spec.validateValue(value)) {
                        return Result.Rejected(
                            "Invalid value '$value' for '${spec.canonical}'. Expected ${spec.valueDescription}."
                        )
                    }
                    canonicalOut += spec.canonical
                    canonicalOut += value
                }
            }
        }
        if (canonicalOut.size > MAX_TOKENS) {
            return Result.Rejected("Custom arguments are limited to $MAX_TOKENS tokens.")
        }
        return Result.Valid(canonicalOut)
    }

    fun isPresetActive(raw: String, preset: SafePreset): Boolean {
        val tokens = (parse(raw) as? Result.Valid)?.tokens ?: return false
        return findSubsequence(tokens, preset.tokens) >= 0
    }

    fun togglePreset(raw: String, preset: SafePreset): String {
        val parsed = parse(raw)
        val current = when (parsed) {
            is Result.Valid -> parsed.tokens.toMutableList()
            is Result.Rejected -> return raw
        }
        val match = findSubsequence(current, preset.tokens)
        if (match >= 0) {
            repeat(preset.tokens.size) { current.removeAt(match) }
        } else {
            // Replace any existing occurrence of the same primary flag before appending.
            val flag = preset.tokens.first()
            val spec = allowedLongFlags[flag]
            val existing = current.indexOf(flag)
            if (existing >= 0) {
                val removeCount = if (spec?.arity == Arity.ONE && existing + 1 < current.size) 2 else 1
                repeat(removeCount) { current.removeAt(existing) }
            }
            current.addAll(preset.tokens)
        }
        return current.joinToString(" ")
    }

    /** Produces a clean human summary without echoing sensitive or noisy raw syntax. */
    fun summarize(raw: String): String {
        val parsed = parse(raw)
        if (parsed !is Result.Valid || parsed.tokens.isEmpty()) {
            return "Off · Optional safe presets and allowlisted flags"
        }
        val activePresetLabels = PRESETS.filter { findSubsequence(parsed.tokens, it.tokens) >= 0 }.map { it.label }
        val flagCount = parsed.tokens.count { it.startsWith("--") }
        return if (activePresetLabels.isNotEmpty() && activePresetLabels.size == flagCount) {
            "Active · ${activePresetLabels.joinToString(", ")}"
        } else if (activePresetLabels.isNotEmpty()) {
            "Active · ${activePresetLabels.joinToString(", ")} + ${flagCount - activePresetLabels.size} custom"
        } else {
            "Active · $flagCount allowlisted ${if (flagCount == 1) "flag" else "flags"}"
        }
    }

    private fun findSubsequence(haystack: List<String>, needle: List<String>): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        for (i in 0..(haystack.size - needle.size)) {
            if ((needle.indices).all { offset -> haystack[i + offset] == needle[offset] }) return i
        }
        return -1
    }

    private fun rejectionReason(rawName: String): String {
        val lower = rawName.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("--no-check-cert") -> "Disabling TLS certificate checks ('$rawName') is blocked for security."
            lower.startsWith("--proxy") || lower.startsWith("--geo-verification-proxy") ->
                "Custom proxy flags ('$rawName') are blocked to protect cookies and local network isolation."
            lower.startsWith("--add-header") ->
                "Custom HTTP headers ('$rawName') are blocked to prevent credential and header injection."
            lower.startsWith("--ppa") || lower.startsWith("--postprocessor-args") ->
                "Direct post-processor arguments ('$rawName') are blocked for safety."
            lower.startsWith("--exec") || lower.startsWith("--use-post") || lower.startsWith("--plugin") || lower.startsWith("--config") ->
                "Execution, plugin, and config flags ('$rawName') are blocked for safety."
            lower.startsWith("--cookie") || lower.startsWith("--netrc") || lower in setOf("-u", "-p", "--username", "--password") ->
                "Credential flags ('$rawName') are blocked. Use SnapTok's encrypted Cookies Vault instead."
            else -> "Flag '$rawName' is not on SnapTok's safe allowlist (full exact flag names only)."
        }
    }

    private fun looksUnsafeValue(value: String): Boolean {
        val lower = value.lowercase(Locale.ROOT)
        return "://" in lower ||
            ".." in lower ||
            '/' in lower ||
            '\\' in lower ||
            '~' in lower ||
            value.any { it.code < 0x20 || it.code == 0x7F }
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
