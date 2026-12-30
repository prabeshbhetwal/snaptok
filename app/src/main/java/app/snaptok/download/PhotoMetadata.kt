package app.snaptok.download

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI

internal class PhotoPostNotIdentified(message: String) : PhotoPostException(message)
internal class IncompletePhotoAlbum(val imageCount: Int, index: Int) :
    PhotoPostException("Image $index is unavailable. The album was not saved.")

/** Reads TikTok's public post metadata. Each layout must name the exact requested post id. */
object PhotoMetadata {
    private val options = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    private val universal = Regex("<script[^>]+id=[\"']__UNIVERSAL_DATA_FOR_REHYDRATION__[\"'][^>]*>(.*?)</script>", options)
    // The earlier web layout. TikTok still serves it to some regions and clients.
    private val sigi = Regex("<script[^>]+id=[\"']SIGI_STATE[\"'][^>]*>(.*?)</script>", options)
    private val frontity = Regex("<script[^>]+id=[\"']__FRONTITY_CONNECT_STATE__[\"'][^>]*>(.*?)</script>", options)
    private val modernEmbed = Regex("""<script\b[^>]*\bid=["']__MODERN_(?:SSR|ROUTER)_DATA__["'][^>]*>(.*?)</script>""", options)
    private const val MISSING = "TikTok did not return this photo post. It may be unavailable or temporarily restricted. Try again later."

    fun parse(html: String, expectedId: String): PhotoPost {
        val modern = universal.find(html)?.groupValues?.get(1)
        val earlier = sigi.find(html)?.groupValues?.get(1)
        if (modern != null) {
            try {
                return parseUniversal(modern, expectedId)
            } catch (missing: PhotoPostNotIdentified) {
                if (earlier == null) throw missing
            } catch (invalid: JSONException) {
                if (earlier == null) throw invalid
            }
        }
        return parseSigi(earlier ?: throw PhotoPostNotIdentified(MISSING), expectedId)
    }

    private fun parseUniversal(raw: String, expectedId: String): PhotoPost {
        val detail = JSONObject(raw).optJSONObject("__DEFAULT_SCOPE__")?.optJSONObject("webapp.video-detail")
        if (detail != null && detail.has("statusCode") && detail.optInt("statusCode", -1) != 0) {
            throw PhotoPostException("TikTok marked this post unavailable. Open the original link to check access.")
        }
        val item = detail?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?: throw PhotoPostNotIdentified("TikTok did not return this photo post. Open the original link to check availability.")
        return item(item, expectedId)
    }

    private fun parseSigi(raw: String, expectedId: String): PhotoPost {
        // The module is keyed by post id, and the item repeats it. Both must match.
        val item = JSONObject(raw).optJSONObject("ItemModule")?.optJSONObject(expectedId)
            ?: throw PhotoPostNotIdentified("TikTok did not return this photo post. Open the original link to check availability.")
        return item(item, expectedId)
    }

    private fun item(item: JSONObject, expectedId: String): PhotoPost {
        if (item.optString("id") != expectedId) throw PhotoPostNotIdentified("The source returned a different post. Nothing was saved.")
        if (item.optBoolean("privateItem") || (item.optBoolean("isContentClassified") && item.optJSONObject("video") == null)) {
            throw PhotoPostException("TikTok restricted access to this post. Open the original link to check access.")
        }
        val images = item.optJSONObject("imagePost")?.optJSONArray("images") ?: throw PhotoPostNotIdentified("The post did not contain downloadable images.")
        // The full image first. The display copy of the same slide is a fallback, never a substitute for a missing slide.
        val urls = orderedImages(images) {
            listOf(it?.optJSONObject("imageURL")?.optJSONArray("urlList"), it?.optJSONObject("displayImage")?.optJSONArray("urlList"))
        }
        val caption = item.optString("desc").take(4000)
        // The current layout nests the author. The earlier one names it directly.
        val creator = item.optJSONObject("author")?.optString("uniqueId") ?: item.optString("author")
        return PhotoPost(expectedId, caption.take(100).ifBlank { "TikTok photos" }, creator.take(200), caption,
            urls, mediaCandidates(listOf(item.optJSONObject("music")?.opt("playUrl"))))
    }

    fun parseEmbed(html: String, expectedId: String): PhotoPost {
        for (script in modernEmbed.findAll(html)) {
            val root = try { JSONObject(script.groupValues[1]) } catch (_: JSONException) { continue }
            val routes = root.optJSONObject("loaderData") ?: root.optJSONObject("data")?.optJSONObject("loaderData")
            val candidates = listOfNotNull(root, root.optJSONObject("data")) +
                routes?.keys()?.asSequence()?.take(32)?.mapNotNull(routes::optJSONObject).orEmpty().toList()
            for (candidate in candidates) {
                val post = candidate.optJSONObject("itemInfo")?.optJSONObject("itemStruct") ?: candidate.optJSONObject("itemStruct")
                val video = candidate.optJSONObject("videoData")
                if (post?.optString("id") != expectedId && video?.optJSONObject("itemInfos")?.optString("id") != expectedId) continue
                if (candidate.has("statusCode") && candidate.optInt("statusCode", -1) != 0) throw PhotoPostException(MISSING)
                if (post != null && post.optString("id") == expectedId) return item(post, expectedId)
                if (video != null) return embedVideo(video, expectedId)
            }
        }
        val raw = frontity.find(html)?.groupValues?.get(1) ?: throw PhotoPostException("TikTok did not return this photo post. Open the original link and try again later.")
        val data = JSONObject(raw).optJSONObject("source")?.optJSONObject("data")?.optJSONObject("/embed/v2/$expectedId")?.optJSONObject("videoData")
            ?: throw PhotoPostException("The photo post is not publicly available right now.")
        return embedVideo(data, expectedId)
    }

    private fun embedVideo(data: JSONObject, expectedId: String): PhotoPost {
        val item = data.optJSONObject("itemInfos")
        if (item?.optString("id") != expectedId) throw PhotoPostException("The source returned a different post. Nothing was saved.")
        val images = data.optJSONObject("imagePostInfo")?.optJSONArray("displayImages") ?: throw PhotoPostException("No public images were returned.")
        val urls = orderedImages(images) { listOf(it?.optJSONArray("urlList")) }
        val sound = data.optJSONObject("musicInfos")?.opt("playUrl")
        val caption = item.optString("text").take(4000)
        return PhotoPost(expectedId, caption.take(100).ifBlank { "TikTok photos" }, data.optJSONObject("authorInfos")?.optString("uniqueId").orEmpty(),
            caption, urls, mediaCandidates(listOf(sound)))
    }

    private fun orderedImages(images: JSONArray, variants: (JSONObject?) -> List<Any?>): List<List<String>> {
        if (images.length() !in 1..50) throw PhotoPostException("Photo posts must contain between 1 and 50 images.")
        return (0 until images.length()).map { index ->
            mediaCandidates(variants(images.optJSONObject(index))).ifEmpty { throw IncompletePhotoAlbum(images.length(), index + 1) }
        }
    }

    private fun mediaCandidates(values: List<Any?>): List<String> = values.asSequence().flatMap { value ->
        when (value) {
            is String -> sequenceOf(value)
            is JSONArray -> (0 until value.length()).asSequence().mapNotNull { value.opt(it) as? String }
            else -> emptySequence()
        }
    }.filter(::mediaURL).distinct().take(4).toList()

    fun mediaURL(value: String): Boolean = runCatching {
        val uri = URI(value); val host = uri.host?.lowercase().orEmpty()
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
            listOf(
                "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com", "tiktokw.us",
                "ttwstatic.com", "byteoversea.com", "bytefcdn-oversea.com", "ibytedtos.com", "byteimg.com", "musical.ly",
            ).any { host == it || host.endsWith(".$it") }
    }.getOrDefault(false)
}
