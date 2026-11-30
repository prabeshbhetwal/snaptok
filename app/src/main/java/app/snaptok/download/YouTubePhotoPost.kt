package app.snaptok.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Reads image attachments from the exact YouTube Community post's public page. */
internal object YouTubePhotoPost {
    private const val MAX_PAGE_BYTES = 3 * 1024 * 1024
    private const val MAX_POST_IMAGES = 10
    private val postPath = Regex("/post/(Ugk[A-Za-z0-9_-]{21,97})")
    private val initialData = Regex("""<script(?:\s+[^>]*)?>\s*(?:var\s+ytInitialData|window\["ytInitialData"\])\s*=\s*""")

    suspend fun load(url: String): PhotoPost? = runInterruptible(Dispatchers.IO) {
        val page = runCatching { URI(url) }.getOrNull() ?: return@runInterruptible null
        val id = postPath.matchEntire(page.rawPath.orEmpty())?.groupValues?.get(1) ?: return@runInterruptible null
        if (!trustedUrl(page, "www.youtube.com")) return@runInterruptible null
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Accept", "text/html")
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            when (val status = connection.responseCode) {
                200 -> parse(readPage(connection), id)
                in 300..399, 401, 404, 410 -> null
                else -> throw IOException("HTTP Error $status: YouTube could not return the public post")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun mediaUrl(value: String): Boolean {
        if (value.length > 2048) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return trustedUrl(uri, "yt3.ggpht.com") && uri.rawPath.orEmpty().length > 1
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
            images = images,
            music = null
        )
    }

    private fun trustedUrl(uri: URI, host: String): Boolean =
        uri.scheme == "https" && uri.host == host && uri.rawUserInfo == null &&
            uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null

    private fun readPage(connection: HttpURLConnection): String {
        if (connection.contentLengthLong > MAX_PAGE_BYTES) throw PhotoPostException("The YouTube post response was too large.")
        return connection.inputStream.use { input ->
            val body = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (body.size() + count > MAX_PAGE_BYTES) throw PhotoPostException("The YouTube post response was too large.")
                body.write(buffer, 0, count)
            }
            body.toString(Charsets.UTF_8.name())
        }
    }

    private fun JSONArray?.objects(): Sequence<JSONObject> =
        if (this == null) emptySequence() else (0 until length()).asSequence().mapNotNull { optJSONObject(it) }

    private fun JSONObject?.text(): String =
        this?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
}
