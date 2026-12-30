package app.snaptok.download

import app.snaptok.security.PublicNetworkGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/** Reads image attachments from the exact YouTube Community post's public page. */
internal object YouTubePhotoPost {
    private const val MAX_PAGE_BYTES = 3 * 1024 * 1024
    private const val MAX_POST_IMAGES = 10
    private val postPath = Regex("/post/(Ugk[A-Za-z0-9_-]{21,97})")
    private val trustedMediaHosts = setOf("yt3.ggpht.com", "yt3.googleusercontent.com", "lh3.googleusercontent.com")
    private val initialData = Regex("""<script(?:\s+[^>]*)?>\s*(?:var\s+ytInitialData|window\[["']ytInitialData["']\])\s*=\s*""")
    private val channelPath = Regex("/channel/UC[A-Za-z0-9_-]{22}/community")
    private val consentHosts = setOf("consent.youtube.com", "consent.google.com")
    private val signInHosts = setOf("accounts.google.com", "accounts.youtube.com")
    internal const val CONSENT = "YouTube asked for a cookie consent choice before showing this post. SnapTok does not answer it for you " +
        "or sign in. Open the post in YouTube to check it, then try again later."
    internal const val SIGN_IN = "YouTube requires sign-in to show this post. It may be members-only, age-restricted or private. " +
        "SnapTok reads community posts without an account. Open the post in YouTube to check it."
    internal const val REMOVED = "YouTube says this post does not exist. It may have been deleted. Nothing was saved."
    internal const val ELSEWHERE = "YouTube sent this post to another page, so it may be removed or unavailable in your region. " +
        "Nothing was saved. Open the post in YouTube to check it."

    suspend fun load(url: String): PhotoPost? = load(url, InetAddress::getAllByName) { it.openConnection() as HttpURLConnection }

    internal suspend fun load(url: String, resolver: (String) -> Array<InetAddress>, open: (URL) -> HttpURLConnection): PhotoPost? =
        runInterruptible(Dispatchers.IO) {
            val start = runCatching { URI(url) }.getOrNull() ?: return@runInterruptible null
            val id = postPath.matchEntire(start.rawPath.orEmpty())?.groupValues?.get(1) ?: return@runInterruptible null
            if (!trustedUrl(start, "www.youtube.com")) return@runInterruptible null
            var page = start
            repeat(4) {
                PublicNetworkGuard.requirePublicUrl(page.toString(), resolver)
                val connection = open(page.toURL())
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Accept", "text/html")
                connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                connection.setRequestProperty("User-Agent", PHOTO_BROWSER_USER_AGENT)
                try {
                    when (val status = connection.responseCode) {
                        200 -> return@runInterruptible read(readPhotoPage(connection, MAX_PAGE_BYTES, "YouTube"), id)
                        301, 302, 303, 307, 308 -> Unit
                        401 -> throw PhotoPostException(SIGN_IN)
                        403, 429, 451 -> throw PhotoHttpException(status, "YouTube")
                        404, 410 -> throw PhotoPostException(REMOVED)
                        else -> throw IOException("HTTP Error $status: YouTube could not return the public post")
                    }
                    page = nextPage(page, connection.getHeaderField("Location"), id)
                } finally {
                    connection.disconnect()
                }
            }
            throw PhotoPostException(ELSEWHERE)
        }

    /** Follows only the post's own canonical pages. Consent and sign-in are reported, never followed. */
    private fun nextPage(current: URI, location: String?, id: String): URI {
        val next = try { current.resolve(location ?: throw PhotoPostException(ELSEWHERE)) }
            catch (_: IllegalArgumentException) { throw PhotoPostException(ELSEWHERE) }
        val host = next.host?.lowercase().orEmpty()
        if (host in consentHosts) throw PhotoPostException(CONSENT)
        if (host in signInHosts) throw PhotoPostException(SIGN_IN)
        val secure = next.scheme == "https" && host == "www.youtube.com" && next.rawUserInfo == null && next.port == -1 && next.rawFragment == null
        val samePost = postPath.matchEntire(next.rawPath.orEmpty())?.groupValues?.get(1) == id && next.rawQuery == null
        val community = channelPath.matches(next.rawPath.orEmpty()) && next.rawQuery == "lb=$id"
        if (!secure || !(samePost || community)) throw PhotoPostException(ELSEWHERE)
        return next
    }

    private fun read(html: String, id: String): PhotoPost? {
        parse(html, id)?.let { return it }
        // A consent interstitial is served in place of the page in some regions.
        if (!initialData.containsMatchIn(html) && consentHosts.any { it in html }) throw PhotoPostException(CONSENT)
        return null
    }

    fun mediaUrl(value: String): Boolean {
        if (value.length > 2048) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return trustedMediaHosts.any { trustedUrl(uri, it) } && uri.rawPath.orEmpty().length > 1
    }

    internal fun parse(html: String, expectedId: String): PhotoPost? {
        val marker = initialData.find(html) ?: return null
        val data = try {
            JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? JSONObject
        } catch (_: JSONException) {
            null
        } ?: return null
        val post = data.optJSONObject("contents")
            ?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs").objects()
            .flatMap { it.optJSONObject("tabRenderer")?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents").objects() }
            .flatMap { it.optJSONObject("itemSectionRenderer")?.optJSONArray("contents").objects() }
            .mapNotNull { it.optJSONObject("backstagePostThreadRenderer")
                ?.optJSONObject("post")?.optJSONObject("backstagePostRenderer") }
            .filter { it.optString("postId") == expectedId }
            .take(2).toList().singleOrNull() ?: return null
        val attachment = post.optJSONObject("backstageAttachment") ?: return null
        if (attachment.length() != 1) return null
        val images = when {
            attachment.has("backstageImageRenderer") -> listOf(attachment)
            attachment.has("postMultiImageRenderer") -> {
                val list = attachment.optJSONObject("postMultiImageRenderer")?.optJSONArray("images") ?: return null
                if (list.length() !in 1..MAX_POST_IMAGES) return null
                val items = list.objects().toList()
                if (items.size != list.length() || items.any { it.length() != 1 }) return null
                items
            }
            else -> return null
        }.map { image ->
            image.optJSONObject("backstageImageRenderer")?.optJSONObject("image")?.optJSONArray("thumbnails")
                .objects()
                .filter { mediaUrl(it.optString("url")) }
                .sortedByDescending { it.optInt("width").toLong() * it.optInt("height") }
                .map { it.optString("url") }.distinct().take(4).toList().takeIf { it.isNotEmpty() }
                ?: return null
        }
        val caption = post.optJSONObject("contentText").text().trim()
        return PhotoPost(
            id = expectedId,
            title = caption.lineSequence().firstOrNull()?.take(160).orEmpty().ifBlank { "YouTube photo post" },
            creator = post.optJSONObject("authorText").text().trim().take(200),
            caption = caption.take(4000),
            images = images
        )
    }

    private fun trustedUrl(uri: URI, host: String): Boolean =
        uri.scheme == "https" && uri.host == host && uri.rawUserInfo == null &&
            uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null

    private fun JSONArray?.objects(): Sequence<JSONObject> =
        if (this == null) emptySequence() else (0 until length()).asSequence().mapNotNull { optJSONObject(it) }

    private fun JSONObject?.text(): String =
        this?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
}
