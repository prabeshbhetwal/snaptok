package app.snaptok.download

import app.snaptok.security.PublicNetworkGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException

/** Reads the focal tweet from the public page's structured response without running its scripts. */
internal object XPhotoPost {
    private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
    private const val PAYLOAD = "{kind:\"Result.Ok\",value:"
    private val script = Regex("<script\\b[^>]*>(.*?)</script\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val hosts = setOf("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
    private val path = Regex("/(?:[A-Za-z0-9_]+/status|i/web/status)/([0-9]{6,})(?:/(photo|video)/([1-9][0-9]*))?/?")
    private val assetPath = Regex("/media/[A-Za-z0-9_-]+(?:\\.(?:jpg|jpeg|png|webp))?")
    private val assetQuery = Regex("(?:name=orig|(?:format=(?:jpg|jpeg|png|webp)&name=orig))")
    // Not 401: the page is always read without an account, so advice to sign in would not help.
    private val temporaryStatus = setOf(403, 408, 429, 500, 502, 503, 504)

    fun isExplicit(url: String): Boolean = route(url)?.kind == "photo"
    fun isUnselectedStatus(url: String): Boolean = route(url)?.kind == ""

    fun mediaUrl(value: String): Boolean {
        val uri = httpsUri(value) ?: return false
        if (uri.host != "pbs.twimg.com" || !assetPath.matches(uri.rawPath)) return false
        val hasExtension = '.' in uri.rawPath
        val query = uri.rawQuery
        return if (query == null) hasExtension else assetQuery.matches(query) && (hasExtension || query.startsWith("format="))
    }

    suspend fun load(url: String): PhotoPost? {
        val requested = route(url) ?: return null
        if (requested.kind == "video") return null
        return try {
            runInterruptible(Dispatchers.IO) {
                val html = readPage(requested.id) ?: return@runInterruptible null
                parse(html, requested.id)?.takeIf { requested.position <= it.images.size }
            }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw error
        }
    }

    internal fun parse(html: String, expectedId: String): PhotoPost? {
        if (html.length > MAX_PAGE_BYTES) return null
        var photos: PhotoPost? = null
        var referencedImages: List<List<String>>? = null
        for (block in script.findAll(html)) for (payload in payloads(block.groupValues[1])) {
            val focal = payload.optJSONObject("data")?.optJSONObject("tweet_result_by_rest_id") ?: continue
            if (focal.optString("rest_id") != expectedId) continue
            val tweet = focal.optJSONObject("result") ?: return null
            if (tweet.optString("rest_id") != expectedId || tweet.optString("__typename") != "Tweet") return null
            val media = tweet.optJSONArray("media_entities2") ?: return null
            val images = orderedImages(media) ?: return null
            if (referencedImages != null && referencedImages != images) return null
            referencedImages = images

            // The richer payload includes the indexed attachment list. Compact copies alone do not prove completeness.
            val links = tweet.optJSONObject("legacy")?.optJSONObject("entities")?.optJSONArray("media") ?: continue
            if (links.length() != images.size || !matchesOrdinals(expectedId, media, links)) return null
            val caption = tweet.optJSONObject("details")?.optString("full_text").orEmpty().take(4_000)
            val creator = tweet.optJSONObject("core")?.optJSONObject("user_results")?.optJSONObject("result")
                ?.optJSONObject("core")?.optString("screen_name").orEmpty().take(200)
            photos = PhotoPost(expectedId, caption.trim().take(100).ifBlank { "X photos" }, creator, caption, images)
        }
        return photos
    }

    private fun orderedImages(media: JSONArray): List<List<String>>? {
        if (media.length() !in 1..4) return null
        val images = mutableListOf<List<String>>()
        val seen = mutableSetOf<String>()
        for (index in 0 until media.length()) {
            val item = media.optJSONObject(index) ?: return null
            if (item.optString("type") != "photo" || !item.isNull("video_info") || !item.isNull("audio_info") ||
                (!item.isNull("ext_playlists") && item.optJSONArray("ext_playlists")?.length() != 0)) return null
            val availability = item.optJSONObject("ext_media_availability")?.optString("status")
            if (availability != null && availability != "Available") return null
            val address = item.optString("media_url_https")
            if (!mediaUrl(address) || !seen.add(URI.create(address).rawPath)) return null
            images += listOf(if ('?' in address) address else "$address?name=orig", address).distinct()
        }
        return images
    }

    private fun matchesOrdinals(id: String, media: JSONArray, links: JSONArray): Boolean = (0 until media.length()).all { index ->
        val ordinal = Route(id, "photo", index + 1)
        route(media.optJSONObject(index)?.optString("expanded_url").orEmpty()) == ordinal &&
            route(links.optJSONObject(index)?.optString("expanded_url").orEmpty()) == ordinal
    }

    private fun payloads(script: String): Sequence<JSONObject> = sequence {
        var offset = 0
        while (offset < script.length) {
            val marker = script.indexOf(PAYLOAD, offset)
            if (marker < 0) break
            val start = marker + PAYLOAD.length
            offset = start
            if (script.getOrNull(start) != '"') continue
            val end = quotedEnd(script, start)
            if (end < 0) continue
            offset = end + 1
            try {
                val json = JSONTokener(script.substring(start, offset)).nextValue() as? String ?: continue
                yield(JSONObject(json))
            } catch (_: JSONException) {
                // This result is not readable structured post data.
            }
        }
    }

    private fun quotedEnd(script: String, start: Int): Int {
        var index = start + 1
        while (index < script.length) {
            when (script[index]) {
                '"' -> return index
                '\\' -> index++
            }
            index++
        }
        return -1
    }

    private fun readPage(id: String): String? {
        var url = URI("https://x.com/i/status/$id")
        repeat(5) {
            if (route(url.toString()) != Route(id, "", 0)) return null
            PublicNetworkGuard.requirePublicUrl(url.toString())
            val connection = url.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", PHOTO_BROWSER_USER_AGENT)
                connection.setRequestProperty("Accept-Encoding", "identity")
                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return readHtml(connection)
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: return null
                        url = try { url.resolve(location) } catch (_: IllegalArgumentException) { return null }
                    }
                    in temporaryStatus -> throw PhotoHttpException(status, "X")
                    else -> return null
                }
            } finally { connection.disconnect() }
        }
        return null
    }

    private fun readHtml(connection: HttpURLConnection): String? {
        val advertisedSize = connection.contentLengthLong
        if (advertisedSize > MAX_PAGE_BYTES) return null
        val bytes = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_PAGE_BYTES - bytes.size() + 1))
                if (count < 0) break
                if (bytes.size() + count > MAX_PAGE_BYTES) return null
                bytes.write(buffer, 0, count)
            }
        }
        if (advertisedSize >= 0 && bytes.size().toLong() != advertisedSize) throw IOException("Incomplete X post response")
        return bytes.toString(Charsets.UTF_8.name())
    }

    private data class Route(val id: String, val kind: String, val position: Int)

    private fun route(value: String): Route? {
        val uri = httpsUri(value) ?: return null
        if (uri.host !in hosts) return null
        val match = path.matchEntire(uri.rawPath) ?: return null
        val (id, kind, index) = match.destructured
        return Route(id, kind, if (index.isEmpty()) 0 else index.toIntOrNull() ?: return null)
    }

    private fun httpsUri(value: String): URI? {
        val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
        return uri.takeIf { it.scheme == "https" && it.host != null && it.port == -1 && it.rawUserInfo == null && it.rawFragment == null }
    }
}
