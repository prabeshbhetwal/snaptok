package app.snaptok.core

import java.net.URI
import java.util.Locale

data class VideoLink(val url: String) {
    companion object {
        private val hosts = setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com", "vm.tiktok.com", "vt.tiktok.com")
        private val instagramHosts = setOf("instagram.com", "www.instagram.com", "m.instagram.com")
        private val twitchHosts = setOf("twitch.tv", "www.twitch.tv", "m.twitch.tv", "clips.twitch.tv")
        private const val clipSlug = "[A-Za-z0-9_-]{1,128}"
        private val channelClip = Regex("/(?:[A-Za-z0-9_]+/)?clip/($clipSlug)/?")
        private val sharedClip = Regex("/($clipSlug)/?")
        private val archiveVideo = Regex("/videos/([1-9][0-9]{0,19})/?")
        private val instagramPost = Regex("/(?:[A-Za-z0-9_][A-Za-z0-9._]*/)?(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)/?")
        private val extraHosts = setOf(
            "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com",
            "facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com", "fb.watch",
            "reddit.com", "www.reddit.com", "old.reddit.com", "v.redd.it", "redd.it",
        )
        private val xHosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
        private val xPost = Regex("/(?:[A-Za-z0-9_]+/status|i/web/status)/([0-9]{6,})(?:/(video|photo)/([1-9][0-9]*))?/?")
        private val urlPattern = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
        private val post = Regex("/@[A-Za-z0-9_][A-Za-z0-9._-]*/(?:video|photo)/[0-9]{6,}/?")
        private val short = Regex("/[A-Za-z0-9]+/?")
        private val namedShort = Regex("/t/[A-Za-z0-9]+/?")
        private val playlistId = Regex("[A-Za-z0-9_-]{10,128}")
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
                val isKnownPlatform = host in hosts || host in xHosts || host in instagramHosts || host in extraHosts || host in twitchHosts
                val path = uri.rawPath.orEmpty()
                if (hasUnsafePath(path, allowSafePercentEncoding = !isKnownPlatform)) return@mapNotNull null

                if (!isKnownPlatform) {
                    if (!allowAnyHttps) return@mapNotNull null
                    if (scheme != "https" || !isSafePublicHost(host)) return@mapNotNull null
                    return@mapNotNull canonicalOpenHttps(uri, host, path)
                }
                if (uri.port != -1) return@mapNotNull null

                if (host in twitchHosts) {
                    if (host != "clips.twitch.tv") {
                        archiveVideo.matchEntire(path)?.let { return@mapNotNull VideoLink("https://www.twitch.tv/videos/${it.groupValues[1]}") }
                    }
                    val route = if (host == "clips.twitch.tv") sharedClip else channelClip
                    val slug = route.matchEntire(path)?.groupValues?.get(1) ?: return@mapNotNull null
                    if (slug.equals("embed", ignoreCase = true)) return@mapNotNull null
                    return@mapNotNull VideoLink("https://clips.twitch.tv/$slug")
                }
                if (host in extraHosts) {
                    val query = parseQuery(uri.rawQuery)
                    when {
                        host.contains("youtube.com") || host == "youtu.be" -> {
                            if (host != "youtu.be") {
                                val postId = Regex("/post/(Ugk[A-Za-z0-9_-]{21,97})/?").matchEntire(path)?.groupValues?.get(1)
                                if (postId != null) return@mapNotNull VideoLink("https://www.youtube.com/post/$postId")
                                if (allowPlaylists && path.trimEnd('/') == "/playlist") {
                                    val list = query["list"].orEmpty()
                                    if (playlistId.matches(list)) return@mapNotNull VideoLink("https://www.youtube.com/playlist?list=$list")
                                }
                            }
                            val id = if (host == "youtu.be") path.trim('/')
                            else if (path == "/watch") query["v"].orEmpty()
                            else Regex("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})/?").matchEntire(path)?.groupValues?.get(1).orEmpty()
                            if (Regex("[A-Za-z0-9_-]{11}").matches(id)) {
                                val list = query["list"]?.takeIf { allowPlaylists && playlistId.matches(it) }
                                return@mapNotNull VideoLink(
                                    if (list != null) "https://www.youtube.com/watch?v=$id&list=$list"
                                    else "https://www.youtube.com/watch?v=$id",
                                )
                            }
                        }
                        host.contains("facebook.com") -> {
                            if (path.trimEnd('/') in listOf("/watch", "/video.php") && query["v"]?.matches(Regex("[0-9]+")) == true) {
                                return@mapNotNull VideoLink("https://www.facebook.com/watch/?v=${query["v"]}")
                            }
                            if (Regex("/(?:reel/[0-9]+|[A-Za-z0-9_-][A-Za-z0-9._-]*/videos/(?:[A-Za-z0-9_-][A-Za-z0-9._-]*/)?[0-9]+|share/[vr]/[A-Za-z0-9]+)/?").matches(path)) {
                                return@mapNotNull VideoLink("https://www.facebook.com${path.trimEnd('/')}/")
                            }
                        }
                        host == "fb.watch" && Regex("/[A-Za-z0-9_-]+/?").matches(path) ->
                            return@mapNotNull VideoLink("https://fb.watch${path.trimEnd('/')}/")
                        host == "redd.it" && Regex("/[a-z0-9]+/?").matches(path) ->
                            return@mapNotNull VideoLink("https://www.reddit.com/comments/${path.trim('/')}/")
                        host == "v.redd.it" && Regex("/[a-z0-9]+/?").matches(path) ->
                            return@mapNotNull VideoLink("https://v.redd.it/${path.trim('/')}")
                        host.endsWith("reddit.com") -> {
                            val id = Regex("/(?:(?:r|user)/[^/]+/)?comments/([a-z0-9]+)(?:/[^/]*)?/?").matchEntire(path)?.groupValues?.get(1)
                            if (id != null) return@mapNotNull VideoLink("https://www.reddit.com/comments/$id/")
                            if (Regex("/r/[A-Za-z0-9_]+/s/[A-Za-z0-9]+/?").matches(path)) {
                                return@mapNotNull VideoLink("https://www.reddit.com${path.trimEnd('/')}/")
                            }
                        }
                    }
                    return@mapNotNull null
                }
                if (host in instagramHosts) {
                    val code = instagramPost.matchEntire(path)?.groupValues?.get(1) ?: return@mapNotNull null
                    return@mapNotNull VideoLink("https://www.instagram.com/p/$code/")
                }
                if (host in xHosts) {
                    val matchPost = xPost.matchEntire(path) ?: return@mapNotNull null
                    val (id, kind, ordinal) = matchPost.destructured
                    if (kind == "photo" && (ordinal.length != 1 || ordinal[0] !in '1'..'4')) return@mapNotNull null
                    val suffix = if (kind.isEmpty()) "" else "/$kind/$ordinal"
                    return@mapNotNull VideoLink("https://x.com/i/status/$id$suffix")
                }
                Regex("/v/([0-9]{6,})\\.html").matchEntire(path)?.let {
                    if (host == "m.tiktok.com") return@mapNotNull VideoLink("https://www.tiktok.com/@_/video/${it.groupValues[1]}")
                }
                val isShortHost = host == "vm.tiktok.com" || host == "vt.tiktok.com"
                when {
                    isShortHost && short.matches(path) -> VideoLink("https://$host/${path.trim('/')}/")
                    !isShortHost && post.matches(path) -> VideoLink("https://www.tiktok.com${path.trimEnd('/')}")
                    !isShortHost && namedShort.matches(path) -> VideoLink("https://www.tiktok.com${path.trimEnd('/')}/")
                    else -> null
                }
            }.distinct().toList()
            require(links.size == 1) {
                if (links.size > 1) "Share one post at a time."
                else if (allowAnyHttps) "Use a supported video, photo, or website link."
                else "Use a supported video or photo link. Profiles and live streams are not supported."
            }
            return links.single()
        }

        private fun hasUnsafePath(path: String, allowSafePercentEncoding: Boolean = false): Boolean {
            if ('\\' in path || ".." in path || path.any { it.code < 0x20 || it.code == 0x7F }) return true
            if ('%' in path) {
                if (!allowSafePercentEncoding || hasUnsafePercentEncoding(path)) return true
            }
            return path.split('/').any { segment ->
                val cleaned = segment.removePrefix("@")
                cleaned.isNotEmpty() && cleaned.all { it == '.' }
            }
        }

        private fun hasUnsafePercentEncoding(path: String): Boolean {
            var index = 0
            while (index < path.length) {
                if (path[index] == '%') {
                    if (index + 2 >= path.length) return true
                    val hi = Character.digit(path[index + 1], 16)
                    val lo = Character.digit(path[index + 2], 16)
                    if (hi < 0 || lo < 0) return true
                    val decoded = (hi shl 4) or lo
                    // Block control chars, '.', '/', '\\', and double-encoded '%'.
                    if (decoded < 0x20 || decoded == 0x7F || decoded == 0x2E || decoded == 0x2F || decoded == 0x5C || decoded == 0x25) {
                        return true
                    }
                    index += 3
                } else {
                    index++
                }
            }
            return false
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

        private fun parseQuery(rawQuery: String?): Map<String, String> = rawQuery.orEmpty()
            .split('&')
            .map { it.split('=', limit = 2) }
            .filter { it.size == 2 }
            .associate { it[0] to it[1] }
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

fun videoPlatform(url: String): String {
    val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
    return when {
        host == "www.tiktok.com" || host == "vm.tiktok.com" || host == "vt.tiktok.com" || host.endsWith(".tiktok.com") -> "TikTok"
        host == "www.instagram.com" || host.endsWith(".instagram.com") -> "Instagram"
        host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com") -> "X"
        host == "www.youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com") -> "YouTube"
        host == "www.facebook.com" || host == "fb.watch" || host.endsWith(".facebook.com") -> "Facebook"
        host == "www.reddit.com" || host == "v.redd.it" || host.endsWith(".reddit.com") -> "Reddit"
        host == "www.twitch.tv" || host == "clips.twitch.tv" || host.endsWith(".twitch.tv") -> "Twitch"
        host == "pinterest.com" || host.endsWith(".pinterest.com") || host == "pin.it" -> "Pinterest"
        host == "threads.net" || host.endsWith(".threads.net") || host == "threads.com" || host.endsWith(".threads.com") -> "Threads"
        host == "bsky.app" || host.endsWith(".bsky.app") -> "Bluesky"
        host == "vimeo.com" || host.endsWith(".vimeo.com") -> "Vimeo"
        host == "soundcloud.com" || host.endsWith(".soundcloud.com") -> "SoundCloud"
        host.isBlank() -> "TikTok"
        else -> "Other HTTPS"
    }
}

class BatchLinks(val links: List<VideoLink>, val skipped: Int)

fun BatchLinks.skippedNote() = if (skipped > 0) " $skipped unsupported link${if (skipped == 1) "" else "s"} skipped." else ""

/** Good links are kept; unsupported ones are counted so one typo cannot sink the batch. */
fun parseBatch(text: String, allowAnyHttps: Boolean = false, allowPlaylists: Boolean = false): BatchLinks {
    require(text.length <= 100_000) { "Batch is too large. Add up to 50 links." }
    val parsed = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE).findAll(text)
        .map { runCatching { VideoLink.parse(it.value, allowAnyHttps = allowAnyHttps, allowPlaylists = allowPlaylists) }.getOrNull() }
        .toList()
    val links = parsed.filterNotNull().distinct()
    require(links.isNotEmpty() && links.size <= 50) { "Add between 1 and 50 supported video links." }
    return BatchLinks(links, parsed.count { it == null })
}
