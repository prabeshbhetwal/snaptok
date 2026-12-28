package app.snaptok.download

import app.snaptok.data.instagramShortcode
import app.snaptok.security.PublicNetworkGuard
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Reads the same public, rich sidecar data the Instagram embed uses to display all its children. */
internal object InstagramPhotoPost {
    private const val MAX_EMBED_BYTES = 2 * 1024 * 1024
    private val postPath = Regex("/p/([A-Za-z0-9_-]{1,40})/?")
    private val mediaId = Regex("[0-9]{6,25}")
    private val contextProperty = Regex("\"contextJSON\"\\s*:\\s*")
    private val richEmbedFlag = Regex("\"isRichEmbed\"\\s*:\\s*true\\b")
    private val sidecarFlag = Regex("\"isSidecar\"\\s*:\\s*true\\b")
    private val allChildren = Regex("\"avoid_render_all_carousel_children\"\\s*:\\s*false\\b")
    private val retryStatuses = setOf(401, 403, 408, 429, 500, 502, 503, 504)

    fun isSource(url: String) = shortcode(url) != null

    suspend fun load(url: String): PhotoPost? = load(url, ::readEmbed)

    internal suspend fun load(url: String, fetch: suspend (String) -> String?): PhotoPost? =
        readPost(url, fetch) { it.photo != null }?.photo

    /** The number of items in the post, photos and videos, or null when the public embed does not prove it. */
    suspend fun countItems(url: String): Int? = countItems(url, ::readEmbed)

    internal suspend fun countItems(url: String, fetch: suspend (String) -> String?): Int? =
        readPost(url, fetch) { true }?.children?.size

    private suspend fun readPost(url: String, fetch: suspend (String) -> String?, usable: (Sidecar) -> Boolean): Sidecar? {
        val code = shortcode(url) ?: return null
        val embed = "https://www.instagram.com/p/$code/embed/"
        val initial = fetch(embed)?.let { parse(it, code) }?.takeIf(usable) ?: return null
        if (!initial.hasCount) {
            // Current rich embeds omit the count. Require the captioned form to confirm the same full ordered ID list.
            val corroboration = fetch("${embed}captioned/")?.let { parse(it, code) }?.takeIf(usable) ?: return null
            if (initial.id != corroboration.id || initial.children != corroboration.children) return null
        }
        return initial
    }

    private suspend fun readEmbed(address: String): String? = photoIo {
        PublicNetworkGuard.requirePublicUrl(address)
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            val status = connection.responseCode
            if (status in retryStatuses) throw PhotoHttpException(status, "Instagram")
            if (status != 200 || connection.contentLengthLong > MAX_EMBED_BYTES) return@photoIo null
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (output.size() <= MAX_EMBED_BYTES) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_EMBED_BYTES - output.size() + 1))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                if (output.size() > MAX_EMBED_BYTES) return@photoIo null
                if (connection.contentLengthLong >= 0 && connection.contentLengthLong != output.size().toLong()) {
                    throw IOException("Incomplete Instagram embed response.")
                }
                output.toString(Charsets.UTF_8.name())
            }
        } finally { connection.disconnect() }
    }

    internal fun shortcode(url: String): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.host != "www.instagram.com" || uri.port != -1 ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return@runCatching null
        postPath.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)
    }.getOrNull()

    /** The download engine names the same item by its shortcode. */
    private fun itemSourceId(number: String) = "Instagram:${instagramShortcode(number)}"

    /** [photo] is null when the post is not made of photos only. */
    private data class Sidecar(val id: String, val children: List<String>, val hasCount: Boolean, val photo: PhotoPost?)

    private fun parse(html: String, expected: String): Sidecar? {
        if (html.length > MAX_EMBED_BYTES) return null
        val isSidecarEntrypoint = "PolarisEmbedSidecarEntrypoint.react" in html
        if (isSidecarEntrypoint && !allChildren.containsMatchIn(html)) return null
        val marker = contextProperty.findAll(html).singleOrNull() ?: return null
        val props = html.substring(maxOf(0, marker.range.first - 512), marker.range.first)
        if (!richEmbedFlag.containsMatchIn(props)) return null
        return try {
            val embedded = JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? String ?: return null
            val json = JSONObject(embedded)
            val context = json.optJSONObject("context") ?: return null
            val contextType = context.optString("type")
            if (context.optString("shortcode") != expected || context.opt("copyright_blocked") != false) return null
            val post = json.optJSONObject("gql_data")?.optJSONObject("shortcode_media") ?: return null
            if (post.optString("shortcode") != expected || post.opt("is_video") != false) return null
            val id = post.optString("id")
            if (!mediaId.matches(id) || "data-media-id=\"$id\"" !in html) return null
            val caption = post.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)
                ?.optJSONObject("node")?.optString("text").orEmpty().take(4000)
            val creator = post.optJSONObject("owner")?.optString("username").orEmpty()

            if (contextType == "GraphImage" && post.optString("__typename") == "GraphImage") {
                val dimensions = post.optJSONObject("dimensions") ?: return null
                val image = post.optString("display_url")
                if (post.optString("video_url").isNotEmpty() || dimensions.optInt("height") <= 0 ||
                    dimensions.optInt("width") <= 0 || !isInstagramPhotoMedia(image)
                ) return null
                return Sidecar(id, listOf(id), hasCount = true, PhotoPost(id, caption.take(100).ifBlank { "Instagram photo" }, creator, caption, listOf(listOf(image)),
                    itemIds = listOf(itemSourceId(id))))
            }

            if (!isSidecarEntrypoint || !sidecarFlag.containsMatchIn(props) ||
                contextType != "GraphSidecar" || post.optString("__typename") != "GraphSidecar"
            ) return null
            val children = post.optJSONObject("edge_sidecar_to_children") ?: return null
            val edges = children.optJSONArray("edges") ?: return null
            if (edges.length() !in 2..50) return null
            if (children.has("page_info") && children.optJSONObject("page_info")?.opt("has_next_page") != false) return null
            val hasCount = children.has("count")
            if (hasCount && children.opt("count") != edges.length()) return null
            val ids = mutableListOf<String>()
            val images = (0 until edges.length()).map { index ->
                val node = edges.optJSONObject(index)?.optJSONObject("node") ?: return null
                val child = node.optString("id")
                if (!mediaId.matches(child) || child == id || child in ids) return null
                ids += child
                val dimensions = node.optJSONObject("dimensions")
                val image = node.optString("display_url")
                val isPhoto = node.opt("is_video") == false && node.optString("video_url").isEmpty() && dimensions != null &&
                    dimensions.optInt("height") > 0 && dimensions.optInt("width") > 0 && isInstagramPhotoMedia(image)
                if (isPhoto) listOf(image) else null
            }
            val photo = if (null in images) null else
                PhotoPost(id, caption.take(100).ifBlank { "Instagram photos" }, creator, caption, images.filterNotNull(),
                    itemIds = ids.map(::itemSourceId))
            Sidecar(id, ids, hasCount, photo)
        } catch (_: JSONException) { null }
    }
}
