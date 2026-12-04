package app.snaptok.core

import java.net.URI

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
        private val extraHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com", "facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com", "fb.watch", "reddit.com", "www.reddit.com", "old.reddit.com", "v.redd.it", "redd.it")
        private val xHosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
        private val xPost = Regex("/(?:[A-Za-z0-9_]+/status|i/web/status)/([0-9]{6,})(?:/(video|photo)/([1-9][0-9]*))?/?")
        private val urlPattern = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
        private val post = Regex("/@[A-Za-z0-9_][A-Za-z0-9._-]*/(?:video|photo)/[0-9]{6,}/?")
        private val short = Regex("/[A-Za-z0-9]+/?")
        private val namedShort = Regex("/t/[A-Za-z0-9]+/?")

        fun parse(text: String): VideoLink {
            require(text.length <= 16_384) { "Shared text is too long." }
            val links = urlPattern.findAll(text).mapNotNull { match ->
                val raw = match.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '}')
                val uri = runCatching { URI(raw) }.getOrNull() ?: return@mapNotNull null
                val host = uri.host?.lowercase() ?: return@mapNotNull null
                if ((host !in hosts && host !in xHosts && host !in instagramHosts && host !in extraHosts && host !in twitchHosts) || uri.userInfo != null || uri.port != -1) return@mapNotNull null
                val path = uri.rawPath.orEmpty()
                if ('%' in path || '\\' in path || ".." in path || path.split('/').any { segment ->
                        val cleaned = segment.removePrefix("@")
                        cleaned.isNotEmpty() && cleaned.all { it == '.' }
                    }) return@mapNotNull null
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
                    val query = uri.rawQuery.orEmpty().split('&').map { it.split('=', limit = 2) }.filter { it.size == 2 }.associate { it[0] to it[1] }
                    when {
                        host.contains("youtube.com") || host == "youtu.be" -> {
                            if (host != "youtu.be") {
                                val postId = Regex("/post/(Ugk[A-Za-z0-9_-]{21,97})/?").matchEntire(path)?.groupValues?.get(1)
                                if (postId != null) return@mapNotNull VideoLink("https://www.youtube.com/post/$postId")
                            }
                            val id = if (host == "youtu.be") path.trim('/') else if (path == "/watch") query["v"].orEmpty() else Regex("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})/?").matchEntire(path)?.groupValues?.get(1).orEmpty()
                            if (Regex("[A-Za-z0-9_-]{11}").matches(id)) return@mapNotNull VideoLink("https://www.youtube.com/watch?v=$id")
                        }
                        host.contains("facebook.com") -> {
                            if (path.trimEnd('/') in listOf("/watch", "/video.php") && query["v"]?.matches(Regex("[0-9]+")) == true) return@mapNotNull VideoLink("https://www.facebook.com/watch/?v=${query["v"]}")
                            if (Regex("/(?:reel/[0-9]+|[A-Za-z0-9_-][A-Za-z0-9._-]*/videos/(?:[A-Za-z0-9_-][A-Za-z0-9._-]*/)?[0-9]+|share/[vr]/[A-Za-z0-9]+)/?").matches(path)) return@mapNotNull VideoLink("https://www.facebook.com${path.trimEnd('/')}/")
                        }
                        host == "fb.watch" && Regex("/[A-Za-z0-9_-]+/?").matches(path) -> return@mapNotNull VideoLink("https://fb.watch${path.trimEnd('/')}/")
                        host == "redd.it" && Regex("/[a-z0-9]+/?").matches(path) -> return@mapNotNull VideoLink("https://www.reddit.com/comments/${path.trim('/')}/")
                        host == "v.redd.it" && Regex("/[a-z0-9]+/?").matches(path) -> return@mapNotNull VideoLink("https://v.redd.it/${path.trim('/')}")
                        host.endsWith("reddit.com") -> {
                            val id = Regex("/(?:(?:r|user)/[^/]+/)?comments/([a-z0-9]+)(?:/[^/]*)?/?").matchEntire(path)?.groupValues?.get(1)
                            if (id != null) return@mapNotNull VideoLink("https://www.reddit.com/comments/$id/")
                            if (Regex("/r/[A-Za-z0-9_]+/s/[A-Za-z0-9]+/?").matches(path)) return@mapNotNull VideoLink("https://www.reddit.com${path.trimEnd('/')}/")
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
                Regex("/v/([0-9]{6,})\\.html").matchEntire(path)?.let { if (host == "m.tiktok.com") return@mapNotNull VideoLink("https://www.tiktok.com/@_/video/${it.groupValues[1]}") }
                val isShortHost = host == "vm.tiktok.com" || host == "vt.tiktok.com"
                when {
                    isShortHost && short.matches(path) -> VideoLink("https://$host/${path.trim('/')}/")
                    !isShortHost && post.matches(path) -> VideoLink("https://www.tiktok.com${path.trimEnd('/')}")
                    !isShortHost && namedShort.matches(path) -> VideoLink("https://www.tiktok.com${path.trimEnd('/')}/")
                    else -> null
                }
            }.distinct().toList()
            require(links.size == 1) { if (links.size > 1) "Share one post at a time." else "Use a supported video-post link or photo post. Profiles and live streams are not supported." }
            return links.single()
        }
    }
}

fun videoPlatform(url: String): String = when (runCatching { URI(url).host }.getOrNull()) {
    "www.instagram.com" -> "Instagram"
    "x.com" -> "X"
    "www.youtube.com" -> "YouTube"
    "www.facebook.com", "fb.watch" -> "Facebook"
    "www.reddit.com", "v.redd.it" -> "Reddit"
    "www.twitch.tv", "clips.twitch.tv" -> "Twitch"
    else -> "TikTok"
}

class BatchLinks(val links: List<VideoLink>, val skipped: Int)

fun BatchLinks.skippedNote() = if (skipped > 0) " $skipped unsupported link${if (skipped == 1) "" else "s"} skipped." else ""

/** Good links are kept; unsupported ones are counted so one typo cannot sink the batch. */
fun parseBatch(text: String): BatchLinks {
    require(text.length <= 100_000) { "Batch is too large. Add up to 50 links." }
    val parsed = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE).findAll(text).map { runCatching { VideoLink.parse(it.value) }.getOrNull() }.toList()
    val links = parsed.filterNotNull().distinct()
    require(links.isNotEmpty() && links.size <= 50) { "Add between 1 and 50 supported video links." }
    return BatchLinks(links, parsed.count { it == null })
}
