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
    private val previewImage = Regex("""<meta\b(?=[^>]*(?:og|twitter):image)(?=[^>]*https://pbs\.twimg\.com/media/)[^>]*>""", RegexOption.IGNORE_CASE)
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

    suspend fun load(url: String, extractor: NativeExtractor): PhotoPost? {
        val requested = route(url) ?: return null
        if (requested.kind == "video") return null
        return try {
            runInterruptible(Dispatchers.IO) {
                val html = readPage(requested.id) ?: return@runInterruptible null
                parse(html, requested.id)?.let { return@runInterruptible it.takeIf { requested.position <= it.images.size } }
                val reason = unavailable(html, requested.id)
                if (reason != null && focalResults(html, requested.id).none()) {
                    // The static page may be only a JavaScript shell. Ask the bundled public extractor for metadata.
                    val data = try {
                        extractor.execute(listOf("--dump-single-json", "--skip-download", "--ignore-no-formats-error",
                            "--socket-timeout", "10", "--retries", "0", "--", "snaptokxphotos:" + requested.id))
                    } catch (error: NativeExtractorException) {
                        val failure = app.snaptok.core.FailurePolicy.classify(error)
                        if (failure.retryable || failure.message.startsWith("The source is limiting")) throw error
                        throw PhotoPostException(reason)
                    }
                    nativeAlbum(data, requested.id)?.let { return@runInterruptible it.takeIf { requested.position <= it.images.size } }
                }
                if (reason != null) throw PhotoPostException(reason)
                null
            }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw error
        }
    }

    internal fun nativeAlbum(data: String, expectedId: String): PhotoPost? {
        if (data.length > MAX_PAGE_BYTES) return null
        val status = try { JSONObject(data) } catch (_: JSONException) { return null }
        if (status.optString("id") != expectedId) return null
        val media = status.optJSONArray("snaptok_photos") ?: return null
        val images = orderedImages(media) ?: return null
        if (!matchesOrdinals(expectedId, media, media)) return null
        val caption = status.optString("title").take(4000)
        return PhotoPost(expectedId, caption.trim().take(100).ifBlank { "X photos" },
            status.optString("uploader").take(200), caption, images)
    }

    internal fun parse(html: String, expectedId: String): PhotoPost? {
        if (html.length > MAX_PAGE_BYTES) return null
        var photos: PhotoPost? = null
        var referencedImages: List<List<String>>? = null
        for (focal in focalResults(html, expectedId)) {
            val tweet = unwrap(focal) ?: return null
            if (tweet.optString("rest_id") != expectedId || tweet.optString("__typename") != "Tweet") return null
            val media = tweet.optJSONArray("media_entities2") ?: return null
            val images = orderedImages(media) ?: return null
            if (referencedImages != null && referencedImages != images) return null
            referencedImages = images

            // The richer payload includes the indexed attachment list. Compact copies alone do not prove completeness.
            val links = tweet.optJSONObject("legacy")?.optJSONObject("entities")?.optJSONArray("media") ?: continue
            if (links.length() != images.size || !matchesOrdinals(expectedId, media, links)) return null
            // Captions and names moved between payload versions. Neither one decides which photos are saved.
            val caption = (tweet.optJSONObject("details")?.optString("full_text")?.takeIf { it.isNotEmpty() }
                ?: tweet.optJSONObject("legacy")?.optString("full_text").orEmpty()).take(4_000)
            val user = tweet.optJSONObject("core")?.optJSONObject("user_results")?.optJSONObject("result")
            val creator = (user?.optJSONObject("core")?.optString("screen_name")?.takeIf { it.isNotEmpty() }
                ?: user?.optJSONObject("legacy")?.optString("screen_name").orEmpty()).take(200)
            photos = PhotoPost(expectedId, caption.trim().take(100).ifBlank { "X photos" }, creator, caption, images)
        }
        return photos
    }

    /** Every structured result for the focal post, under either name X has used for it. */
    private fun focalResults(html: String, expectedId: String): Sequence<JSONObject> =
        script.findAll(html).flatMap { payloads(it.groupValues[1]) }.mapNotNull { payload ->
            val data = payload.optJSONObject("data")
            (data?.optJSONObject("tweet_result_by_rest_id") ?: data?.optJSONObject("tweetResult"))
                // The newer name omits the outer id, so the inner post names it instead.
                ?.takeIf { focal -> focal.optString("rest_id").ifEmpty { unwrap(focal)?.optString("rest_id").orEmpty() } == expectedId }
        }

    /** A post with visibility limits is wrapped. Its inner post must still be the exact focal post. */
    private fun unwrap(focal: JSONObject): JSONObject? {
        val result = focal.optJSONObject("result") ?: return null
        return if (result.optString("__typename") == "TweetWithVisibilityResults") result.optJSONObject("tweet") else result
    }

    /** Why a page that is not a readable album still settles the outcome, or null to keep the generic result. */
    internal fun unavailable(html: String, expectedId: String): String? {
        if (html.length > MAX_PAGE_BYTES) return null
        val results = focalResults(html, expectedId).toList()
        if (results.any { unwrap(it)?.optString("__typename").orEmpty() in setOf("TweetTombstone", "TweetUnavailable") }) {
            return "X says this post is unavailable. It may be deleted, protected or limited to signed-in viewers. Nothing was saved."
        }
        if (results.isNotEmpty()) return null
        // No structured post data at all: the static shell X serves without running its scripts.
        return if (previewImage.containsMatchIn(html)) {
            "X showed only a preview image of this post, so SnapTok could not confirm the full photo album. Nothing was saved. Open the original post on X to check it."
        } else {
            "X returned its page without this post's public data, so SnapTok could not check it for photos. SnapTok does not sign in to X. Open the original post on X to check it."
        }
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
