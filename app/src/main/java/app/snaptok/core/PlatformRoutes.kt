package app.snaptok.core

import java.util.Locale

/**
 * Canonical public post routes for the exact host allowlists below. Every route returns the
 * canonical source URL or null to reject; callers must already have checked scheme, port,
 * credentials and path safety.
 */
internal object PlatformRoutes {
    private val tiktokHosts = setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com", "vm.tiktok.com", "vt.tiktok.com")
    val instagramHosts = setOf("instagram.com", "www.instagram.com", "m.instagram.com")
    private val twitchHosts = setOf("twitch.tv", "www.twitch.tv", "m.twitch.tv", "clips.twitch.tv")
    private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com")
    private val facebookHosts = setOf("facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com", "fb.watch")
    private val redditHosts = setOf(
        "reddit.com", "www.reddit.com", "old.reddit.com", "sh.reddit.com", "m.reddit.com", "np.reddit.com", "v.redd.it", "redd.it",
    )
    private val xHosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")

    // Twitch
    private const val clipSlug = "[A-Za-z0-9_-]{1,128}"
    private val channelClip = Regex("/(?:[A-Za-z0-9_]+/)?clip/($clipSlug)/?")
    private val sharedClip = Regex("/($clipSlug)/?")
    private val archiveVideo = Regex("/videos/([1-9][0-9]{0,19})/?")

    // YouTube
    private const val ugk = "Ugk[A-Za-z0-9_-]{21,97}"
    private val ugkId = Regex(ugk)
    // Clip ids share only the "Ug" prefix with posts (bundled yt-dlp fixture: UgytZKpehg-hEMBSn3F4AaABCQ).
    private const val clipId = "Ug[A-Za-z0-9_-]{16,98}"
    private val ytVideoId = Regex("[A-Za-z0-9_-]{11}")
    private val ytShortLink = Regex("/([A-Za-z0-9_-]{11})/?")
    private val ytPathVideo = Regex("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})/?")
    private val ytPost = Regex("/post/($ugk)/?")
    private val ytClip = Regex("/clip/($clipId)/?")
    private val ytCommunity = Regex("/(?:channel/UC[A-Za-z0-9_-]{22}|@[A-Za-z0-9._%-]{1,150})/community/?")
    private val playlistId = Regex("[A-Za-z0-9_-]{10,128}")

    // Facebook
    private const val fbName = "[A-Za-z0-9_-][A-Za-z0-9._-]*"
    private const val fbPostId = "(?:[0-9]{1,25}|pfbid[A-Za-z0-9]{10,100})"
    private val fbPath = Regex(
        "/(?:reel/[0-9]+|$fbName/videos/(?:[A-Za-z0-9_%-][A-Za-z0-9._%-]*/)?[0-9]+|share/[vrp]/[A-Za-z0-9]+)/?",
    )
    private val fbGroupPost = Regex("/groups/($fbName)/(?:posts|permalink)/($fbPostId)/?")
    private val fbPagePost = Regex("/($fbName)/posts/($fbPostId)/?")
    private val fbPostIdOnly = Regex(fbPostId)
    // Top-level Facebook routes that are never page names.
    private val fbReserved = setOf(
        "groups", "watch", "share", "reel", "reels", "events", "marketplace", "gaming", "hashtag", "pages", "people",
        "photo", "photos", "photo.php", "video.php", "story.php", "permalink.php", "profile.php", "login", "search", "stories",
    )
    private val digits = Regex("[0-9]{1,25}")

    // Reddit: post ids are base36; links may carry them in upper case.
    private const val redditId = "[A-Za-z0-9]{1,16}"
    private val redditComments = Regex(
        "/(?:(?:r|u|user)/[^/]+/)?comments/($redditId)(?:/[^/]+(?:/$redditId)?)?/?",
        RegexOption.IGNORE_CASE,
    )
    private val redditGallery = Regex("/gallery/($redditId)/?", RegexOption.IGNORE_CASE)
    private val redditShare = Regex("/r/[A-Za-z0-9_]+/s/[A-Za-z0-9]+/?")
    private val redditShort = Regex("/($redditId)/?")
    private val vReddit = Regex("/[a-z0-9]+/?")

    // Instagram: "share" is a route, never a username, and a share token is never a post code.
    private const val igCode = "[A-Za-z0-9_-]{1,40}" // InstagramPhotoPost.postPath uses the same bound.
    private val igPost = Regex("/(?:([A-Za-z0-9_][A-Za-z0-9._]*)/)?(reel|reels|p|tv)/($igCode)/?")
    private val igStory = Regex("/stories/([A-Za-z0-9_](?:[A-Za-z0-9._]{0,28}[A-Za-z0-9_])?)/([1-9][0-9]{5,19})/?")
    private val igShare = Regex("/share/(?:(reel|p)/)?([A-Za-z0-9_-]{5,64})/?")
    private val igReserved = setOf("reel", "reels", "p", "tv", "stories", "explore", "accounts", "direct", "audio")

    // X
    private val xPost = Regex("/(?:[A-Za-z0-9_]+/status(?:es)?|i/web/status)/([0-9]{6,})(?:/(video|photo)/([1-9][0-9]*))?/?")

    // TikTok
    private val ttPost = Regex("/@[A-Za-z0-9_][A-Za-z0-9._-]*/(?:video|photo)/[0-9]{6,}/?")
    private const val ttShortCode = "[A-Za-z0-9_-]{1,64}"
    private val ttShort = Regex("/$ttShortCode/?")
    private val ttNamedShort = Regex("/t/$ttShortCode/?")
    private val ttById = Regex("/(?:v/([0-9]{6,})\\.html|embed(?:/v2)?/([0-9]{6,})/?)")

    fun isKnownHost(host: String): Boolean = host in tiktokHosts || host in xHosts || host in instagramHosts ||
        host in youtubeHosts || host in facebookHosts || host in redditHosts || host in twitchHosts

    fun canonical(host: String, path: String, rawQuery: String?, allowPlaylists: Boolean): String? = when (host) {
        in twitchHosts -> twitch(host, path)
        in youtubeHosts -> {
            val keys = buildSet {
                if (host != "youtu.be" && isExactly(path, "/watch")) add("v")
                if (host != "youtu.be" && ytCommunity.matches(path)) add("lb")
                if (allowPlaylists && (host == "youtu.be" || isExactly(path, "/watch") ||
                        isExactly(path, "/playlist") || ytPathVideo.matches(path))) add("list")
            }
            parseQuery(rawQuery, keys)?.let { youtube(host, path, it, allowPlaylists) }
        }
        in facebookHosts -> {
            val keys = when (path.trimEnd('/')) {
                "/permalink.php", "/story.php" -> setOf("id", "story_fbid")
                "/watch", "/video.php" -> setOf("v")
                else -> emptySet()
            }
            parseQuery(rawQuery, keys)?.let { facebook(host, path, it) }
        }
        in redditHosts -> reddit(host, path)
        in instagramHosts -> instagram(path)
        in xHosts -> x(path)
        in tiktokHosts -> tiktok(host, path)
        else -> null
    }

    /** Post or reel named by a direct Instagram path, with its code; null for share tokens and other routes. */
    fun instagramPost(path: String): Pair<InstagramKind, String>? {
        val match = igPost.matchEntire(path) ?: return null
        if (match.groupValues[1].equals("share", ignoreCase = true)) return null
        val kind = when (match.groupValues[2]) {
            "p" -> InstagramKind.POST
            "tv" -> InstagramKind.TV
            else -> InstagramKind.REEL
        }
        return kind to match.groupValues[3]
    }

    fun isInstagramShare(path: String): Boolean = instagramShare(path) != null

    private fun instagramShare(path: String): MatchResult? =
        igShare.matchEntire(path)?.takeIf { it.groupValues[2].lowercase(Locale.ROOT) !in igReserved }

    private fun twitch(host: String, path: String): String? {
        if (host != "clips.twitch.tv") {
            archiveVideo.matchEntire(path)?.let { return "https://www.twitch.tv/videos/${it.groupValues[1]}" }
        }
        val route = if (host == "clips.twitch.tv") sharedClip else channelClip
        val slug = route.matchEntire(path)?.groupValues?.get(1) ?: return null
        return if (slug.equals("embed", ignoreCase = true)) null else "https://clips.twitch.tv/$slug"
    }

    private fun youtube(host: String, path: String, query: Map<String, String>, allowPlaylists: Boolean): String? {
        if (host != "youtu.be") {
            ytPost.matchEntire(path)?.let { return "https://www.youtube.com/post/${it.groupValues[1]}" }
            ytClip.matchEntire(path)?.let { return "https://www.youtube.com/clip/${it.groupValues[1]}" }
            if (ytCommunity.matches(path)) {
                return query["lb"]?.takeIf(ugkId::matches)?.let { "https://www.youtube.com/post/$it" }
            }
            if (allowPlaylists && isExactly(path, "/playlist")) {
                val list = query["list"].orEmpty()
                if (playlistId.matches(list)) return "https://www.youtube.com/playlist?list=$list"
            }
        }
        val id = when {
            host == "youtu.be" -> ytShortLink.matchEntire(path)?.groupValues?.get(1).orEmpty()
            isExactly(path, "/watch") -> query["v"].orEmpty()
            else -> ytPathVideo.matchEntire(path)?.groupValues?.get(1).orEmpty()
        }
        if (!ytVideoId.matches(id)) return null
        val list = query["list"]?.takeIf { allowPlaylists && playlistId.matches(it) }
        return if (list != null) "https://www.youtube.com/watch?v=$id&list=$list" else "https://www.youtube.com/watch?v=$id"
    }

    private fun facebook(host: String, path: String, query: Map<String, String>): String? {
        if (host == "fb.watch") {
            return if (Regex("/[A-Za-z0-9_-]+/?").matches(path)) "https://fb.watch${path.trimEnd('/')}/" else null
        }
        val trimmed = path.trimEnd('/')
        if ((isExactly(path, "/watch") || isExactly(path, "/video.php")) && query["v"]?.let(digits::matches) == true) {
            return "https://www.facebook.com/watch/?v=${query["v"]}"
        }
        if (isExactly(path, "/permalink.php") || isExactly(path, "/story.php")) {
            val story = query["story_fbid"]?.takeIf(fbPostIdOnly::matches) ?: return null
            val owner = query["id"]?.takeIf(digits::matches) ?: return null
            return "https://www.facebook.com/permalink.php?story_fbid=$story&id=$owner"
        }
        fbGroupPost.matchEntire(path)?.let { return "https://www.facebook.com/groups/${it.groupValues[1]}/posts/${it.groupValues[2]}/" }
        fbPagePost.matchEntire(path)?.let {
            if (it.groupValues[1].lowercase(Locale.ROOT) !in fbReserved) return "https://www.facebook.com/${it.groupValues[1]}/posts/${it.groupValues[2]}/"
        }
        return if (fbPath.matches(path)) "https://www.facebook.com$trimmed/" else null
    }

    private fun reddit(host: String, path: String): String? {
        fun post(id: String) = "https://www.reddit.com/comments/${id.lowercase(Locale.ROOT)}/"
        return when (host) {
            "redd.it" -> redditShort.matchEntire(path)?.let { post(it.groupValues[1]) }
            "v.redd.it" -> if (vReddit.matches(path)) "https://v.redd.it/${path.trim('/')}" else null
            else -> redditComments.matchEntire(path)?.let { post(it.groupValues[1]) }
                ?: redditGallery.matchEntire(path)?.let { post(it.groupValues[1]) }
                ?: if (redditShare.matches(path)) "https://www.reddit.com${path.trimEnd('/')}/" else null
        }
    }

    /** Older Library keys use /p/ for the same shortcode. Keep the source route for extraction. */
    fun requestIdentity(url: String): String {
        if (!url.startsWith("https://www.instagram.com/")) return url
        val post = instagramPost(url.removePrefix("https://www.instagram.com")) ?: return url
        return "https://www.instagram.com/p/${post.second}/"
    }

    private fun instagram(path: String): String? {
        igStory.matchEntire(path)?.let { story ->
            val creator = story.groupValues[1].lowercase(Locale.ROOT)
            if (creator == "highlights" || creator in igReserved || ".." in creator) return null
            return "https://www.instagram.com/stories/$creator/${story.groupValues[2]}/"
        }
        instagramShare(path)?.let { share ->
            val kind = share.groupValues[1].let { if (it.isEmpty()) "" else "$it/" }
            return "https://www.instagram.com/share/$kind${share.groupValues[2]}/"
        }
        return instagramPost(path)?.let { "https://www.instagram.com/${it.first.segment}/${it.second}/" }
    }

    private fun x(path: String): String? {
        val match = xPost.matchEntire(path) ?: return null
        val (id, kind, ordinal) = match.destructured
        if (kind == "photo" && (ordinal.length != 1 || ordinal[0] !in '1'..'4')) return null
        val suffix = if (kind.isEmpty()) "" else "/$kind/$ordinal"
        return "https://x.com/i/status/$id$suffix"
    }

    private fun tiktok(host: String, path: String): String? {
        if (host == "vm.tiktok.com" || host == "vt.tiktok.com") {
            return if (ttShort.matches(path)) "https://$host/${path.trim('/')}/" else null
        }
        ttById.matchEntire(path)?.let { match ->
            val id = match.groupValues[1].ifEmpty { match.groupValues[2] }
            return "https://www.tiktok.com/@_/video/$id"
        }
        return when {
            ttPost.matches(path) -> "https://www.tiktok.com${path.trimEnd('/')}"
            ttNamedShort.matches(path) -> "https://www.tiktok.com${path.trimEnd('/')}/"
            else -> null
        }
    }

    private fun isExactly(path: String, route: String) = path == route || path == "$route/"

    /** Raw query values, or null when an identifying key repeats with conflicting values. */
    fun parseQuery(rawQuery: String?, identifyingKeys: Set<String>): Map<String, String>? {
        val values = mutableMapOf<String, String>()
        for (pair in rawQuery.orEmpty().split('&')) {
            val key = normalizeUnreservedEscapes(pair.substringBefore('='))
            if (key !in identifyingKeys) continue
            val value = pair.substringAfter('=', "")
            val previous = values.put(key, value)
            if (previous != null && previous != value) return null
        }
        return values
    }
}
