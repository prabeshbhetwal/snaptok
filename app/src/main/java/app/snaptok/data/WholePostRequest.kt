package app.snaptok.data

import app.snaptok.download.InstagramPhotoPost
import app.snaptok.download.savesWholePost

/**
 * The key that a request with these options is stored under.
 *
 * SnapTok 2.1.0 saved one item of an Instagram post and marked the post Saved. Asking for such a post again gets an
 * entry of its own, so the rest can be saved while the earlier entry and its file stay as they are. Asking for item 1
 * alone finds that earlier entry, but only while its file is [available]: downloading it again would save the whole post.
 */
internal suspend fun DownloadDao.requestKeyFor(
    url: String,
    options: DownloadOptions,
    available: suspend (DownloadJob) -> Boolean = { true },
): String {
    val key = downloadRequestKey(url, options)
    if (options.itemIndex == FIRST_ITEM_ONLY) {
        val older = downloadRequestKey(url, options.copy(itemIndex = 1))
        // Audio always comes from item 1, however it was asked for.
        if (options.audioOnly) return older
        val earlier = if (findRequest(key) == null) findRequest(older) else null
        return if (earlier != null && earlier.holdsOneItemOfAPost() && available(earlier)) older else key
    }
    return storedKey(key)
}

/**
 * The key that a request with this plain [downloadRequestKey] is stored under, or would be. A whole post saved beside
 * an older single item of it has a key of its own.
 */
internal suspend fun DownloadDao.storedKey(key: String): String {
    val whole = "$key|post"
    return if (findRequest(whole) != null || findRequest(key)?.holdsOneItemOfAPost() == true) whole else key
}

/** Item 1 on its own was stored as 1 before it became a separate choice. The caller must compare the files as well. */
internal fun sameItem(first: Int, second: Int) = maxOf(first, 1) == maxOf(second, 1)

private fun DownloadJob.holdsOneItemOfAPost(): Boolean {
    if (status != JobStatus.SAVED || !savesWholePost(this)) return false
    if (outputs().filterNot { it.mimeType.startsWith("text/") || it.mimeType == "application/x-subrip" }
            .singleOrNull()?.mimeType?.startsWith("video/") != true) return false
    // A single video carries the ID of the post itself, and a slideshow the number of its album.
    val media = sourceId.substringAfter("Instagram:", "")
    val isPost = media.isNotEmpty() && (InstagramPhotoPost.shortcode(url).orEmpty().startsWith(media) || media.all(Char::isDigit))
    return !isPost
}
