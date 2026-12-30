package app.snaptok.download

import app.snaptok.core.AvailableQualities
import app.snaptok.core.MediaChoice
import app.snaptok.core.VideoLink
import app.snaptok.core.VideoQuality
import app.snaptok.core.hostMatches
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

private val youTubeId = Regex("[A-Za-z0-9_-]{11}")
private val vimeoId = Regex("[0-9]{1,19}")

/**
 * Lists a playlist that was read without opening its items. Items that cannot be saved are counted, never dropped silently.
 * An answer without a list of items is an incomplete read, not a playlist with one item.
 */
internal fun playlistChoices(info: JSONObject, url: String, cap: Int): AvailableQualities {
    val entries = info.optJSONArray("entries") ?: JSONArray()
    val choices = (0 until entries.length()).mapNotNull { i ->
        val entry = entries.optJSONObject(i) ?: return@mapNotNull null
        val entryUrl = resolvePlaylistEntryUrl(url, entry).ifBlank { return@mapNotNull null }
        MediaChoice(i + 1, entry.optString("title").takeUnless { it.isBlank() || it == "null" } ?: "Item ${i + 1}", entryUrl)
    }
    // The source can state more items than it returned. Items above the cap were never asked for.
    val stated = info.optInt("playlist_count").coerceAtLeast(if (info.optJSONArray("entries") == null) 1 else 0)
    return AvailableQualities(
        url = url,
        title = info.optString("title").takeUnless { it.isBlank() || it == "null" } ?: "Playlist",
        heights = VideoQuality.defaults.filter { it > 0 },
        items = choices,
        isPlaylist = true,
        capReached = entries.length() >= cap || stated > cap,
        unreadable = maxOf(entries.length(), minOf(stated, cap)) - choices.size,
    )
}

/** The public HTTPS page of an entry, or blank when it has none. A download checks the address again before it connects. */
internal fun resolvePlaylistEntryUrl(parentUrl: String, entry: JSONObject): String {
    fun text(key: String) = entry.optString(key).trim().takeUnless { it.isEmpty() || it == "null" }
    val parent = runCatching { URI(parentUrl) }.getOrNull() ?: return ""
    val links = listOfNotNull(text("webpage_url"), text("url"))
    links.firstNotNullOfOrNull { publicPage(parent, it) }?.let { return it }

    val host = parent.host?.lowercase().orEmpty()
    val id = text("id") ?: links.firstOrNull().orEmpty()
    return when {
        hostMatches(host, "youtube.com") && youTubeId.matches(id) -> "https://www.youtube.com/watch?v=$id"
        hostMatches(host, "vimeo.com") && vimeoId.matches(id) -> "https://vimeo.com/$id"
        else -> ""
    }
}

private fun publicPage(parent: URI, link: String): String? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    // Extractors also put a bare id here, which is not a path.
    if (!uri.isAbsolute && '/' !in link) return null
    val page = parent.resolve(uri)
    val secure = when (page.scheme?.lowercase()) {
        "https" -> page.toString()
        "http" -> "https" + page.toString().substring("http".length)
        else -> return null
    }
    return runCatching { VideoLink.parse(secure, allowAnyHttps = true, allowPlaylists = false).url }.getOrNull()
}
