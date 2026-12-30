package app.snaptok.core

import java.net.URI
import java.util.Locale

data class VideoLink(val url: String) {
    companion object {
        private val urlPattern = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
        private val blockedTlds = setOf("localhost", "local", "internal", "lan", "home", "arpa", "onion", "test", "invalid", "localdomain")
        private val trackingParams = setOf("fbclid", "gclid", "si", "igsh", "igshid", "ref_src", "ref_url", "tt_medium", "feature")
        private val ipv4Literal = Regex("^[0-9]{1,3}(?:\\.[0-9]{1,3}){3}$")
        private val numericHost = Regex("^(?:0x[0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+))*$")
        private val validDnsLabel = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

        fun parse(text: String, allowAnyHttps: Boolean = false, allowPlaylists: Boolean = false): VideoLink {
            require(text.length <= 16_384) { "Shared text is too long." }
            val links = urlPattern.findAll(text).mapNotNull { match ->
                val raw = match.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '}')
                val uri = runCatching { URI(raw) }.getOrNull() ?: return@mapNotNull null
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                val host = uri.host?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                if (uri.userInfo != null || (uri.port != -1 && uri.port != 443)) return@mapNotNull null
                if (uri.port == 443 && scheme != "https") return@mapNotNull null
                val isKnownPlatform = PlatformRoutes.isKnownHost(host)
                val path = uri.rawPath.orEmpty()
                if (isUnsafeLinkPath(path)) return@mapNotNull null

                if (!isKnownPlatform) {
                    if (!allowAnyHttps) return@mapNotNull null
                    if (scheme != "https" || !isSafePublicHost(host)) return@mapNotNull null
                    return@mapNotNull canonicalOpenHttps(uri, host, path)
                }
                if (uri.port != -1) return@mapNotNull null
                PlatformRoutes.canonical(host, normalizeUnreservedEscapes(path), uri.rawQuery, allowPlaylists)?.let(::VideoLink)
            }.distinctBy { PlatformRoutes.requestIdentity(it.url) }.toList()
            require(links.size == 1) {
                if (links.size > 1) "Share one post at a time."
                else if (allowAnyHttps) "Use a supported video, photo, or website link."
                else "Use a supported video or photo link. Profiles and live streams are not supported."
            }
            return links.single()
        }

        internal fun isSafePublicHost(host: String): Boolean {
            if (host.isBlank() || host.length > 253) return false
            if (host.startsWith("[") || ':' in host) return false // Reject all IPv6 literals
            if (host.startsWith(".") || host.endsWith(".")) return false
            if (ipv4Literal.matches(host) || numericHost.matches(host)) return false
            val labels = host.split('.')
            if (labels.size < 2) return false
            if (labels.any { !validDnsLabel.matches(it) }) return false
            val tld = labels.last()
            if (tld.length < 2 || tld in blockedTlds || tld.all { it.isDigit() }) return false
            if (labels.first() == "localhost") return false
            return true
        }

        private fun canonicalOpenHttps(uri: URI, host: String, path: String): VideoLink? {
            val cleanPath = path.ifBlank { "/" }
            val queryPairs = uri.rawQuery.orEmpty().split('&').filter { it.isNotBlank() }.mapNotNull { pair ->
                val key = pair.substringBefore('=').lowercase(Locale.ROOT)
                if (key.startsWith("utm_") || key in trackingParams) null else pair
            }
            if (cleanPath == "/" && queryPairs.isEmpty()) return null
            if (queryPairs.any { it.any { c -> c.code < 0x20 || c.code == 0x7F || c == '\\' } }) return null
            val querySuffix = if (queryPairs.isEmpty()) "" else "?" + queryPairs.joinToString("&")
            return VideoLink("https://$host$cleanPath$querySuffix")
        }

        fun isPlaylistUrl(url: String): Boolean = app.snaptok.core.isPlaylistUrl(url)
    }
}

fun isPlaylistUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val path = uri.rawPath.orEmpty()
    val query = uri.rawQuery.orEmpty()
    return (hostMatches(host, "youtube.com") && (path.trimEnd('/') == "/playlist" || "list=" in query)) ||
        (hostMatches(host, "soundcloud.com") && "/sets/" in path) ||
        (hostMatches(host, "vimeo.com") && ("/album/" in path || "/showcase/" in path))
}

internal fun hostMatches(host: String, domain: String): Boolean =
    host == domain || host.endsWith(".$domain")

// Explicit country domains supported by the bundled Pinterest extractor, for pin URLs only.
private val pinterestDomain = Regex(
    """(?:(?:www|m|[a-z]{2})\.)?pinterest\.(?:com|fr|de|ch|jp|cl|ca|it|co\.uk|nz|ru|com\.au|at|pt|co\.kr|es|com\.mx|""" +
        """dk|ph|th|com\.uy|co|nl|info|kr|ie|vn|com\.vn|ec|mx|in|pe|co\.at|hu|co\.in|co\.nz|id|com\.ec|com\.py|tw|be|uk|com\.bo|com\.pe)""",
)
private val pinPath = Regex("""/pin/(?:[\p{L}\p{N}_%-]+--)?[0-9]+/?""")

internal fun isPinterestPin(uri: URI): Boolean =
    pinterestDomain.matches(uri.host?.lowercase(Locale.ROOT).orEmpty()) && pinPath.matches(uri.rawPath.orEmpty())

fun videoPlatform(url: String): String {
    if (url == IMPORTED_MEDIA_URL) return "Imported"
    val uri = runCatching { URI(url) }.getOrNull() ?: return "Other HTTPS"
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    return when {
        host == "www.tiktok.com" || host == "vm.tiktok.com" || host == "vt.tiktok.com" || host.endsWith(".tiktok.com") -> "TikTok"
        host == "www.instagram.com" || host.endsWith(".instagram.com") -> "Instagram"
        host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com") -> "X"
        host == "www.youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com") -> "YouTube"
        host == "www.facebook.com" || host == "fb.watch" || host.endsWith(".facebook.com") -> "Facebook"
        host == "www.reddit.com" || host == "v.redd.it" || host.endsWith(".reddit.com") -> "Reddit"
        host == "www.twitch.tv" || host == "clips.twitch.tv" || host.endsWith(".twitch.tv") -> "Twitch"
        host == "pinterest.com" || host.endsWith(".pinterest.com") || host == "pin.it" || isPinterestPin(uri) -> "Pinterest"
        host == "threads.net" || host.endsWith(".threads.net") || host == "threads.com" || host.endsWith(".threads.com") -> "Threads"
        host == "bsky.app" || host.endsWith(".bsky.app") -> "Bluesky"
        host == "vimeo.com" || host.endsWith(".vimeo.com") -> "Vimeo"
        host == "soundcloud.com" || host.endsWith(".soundcloud.com") -> "SoundCloud"
        // A blank or malformed host is unknown, never a guessed platform.
        else -> "Other HTTPS"
    }
}

/** Sentinel URL stored for media imported from the device rather than downloaded. */
const val IMPORTED_MEDIA_URL = "snaptok:import"

class BatchLinks(val links: List<VideoLink>, val skipped: Int)

fun BatchLinks.skippedNote() = if (skipped > 0) " $skipped unsupported link${if (skipped == 1) "" else "s"} skipped." else ""

/** Good links are kept; unsupported ones are counted so one typo cannot sink the batch. */
fun parseBatch(text: String, allowAnyHttps: Boolean = false, allowPlaylists: Boolean = false): BatchLinks {
    require(text.length <= 100_000) { "Batch is too large. Add up to 50 links." }
    val parsed = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE).findAll(text)
        .map { runCatching { VideoLink.parse(it.value, allowAnyHttps = allowAnyHttps, allowPlaylists = allowPlaylists) }.getOrNull() }
        .toList()
    val links = parsed.filterNotNull().distinctBy { PlatformRoutes.requestIdentity(it.url) }
    require(links.isNotEmpty() && links.size <= 50) { "Add between 1 and 50 supported video links." }
    return BatchLinks(links, parsed.count { it == null })
}
