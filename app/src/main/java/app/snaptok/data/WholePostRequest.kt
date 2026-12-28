package app.snaptok.data

import app.snaptok.download.InstagramPhotoPost
import app.snaptok.download.savesWholePost

/**
 * The key that a request with these options is stored under.
 *
 * SnapTok 2.1.0 saved one item of an Instagram post and marked the post Saved. Asking for such a post again gets an
 * entry of its own, so the rest can be saved while the earlier entry and its file stay as they are.
 */
internal suspend fun DownloadDao.requestKeyFor(url: String, options: DownloadOptions): String {
    val key = downloadRequestKey(url, options)
    val whole = "$key|post"
    return if (findRequest(whole) != null || findRequest(key)?.holdsOneItemOfAPost() == true) whole else key
}

private fun DownloadJob.holdsOneItemOfAPost(): Boolean {
    if (status != JobStatus.SAVED || !savesWholePost(this)) return false
    if (outputs().filterNot { it.mimeType.startsWith("text/") || it.mimeType == "application/x-subrip" }
            .singleOrNull()?.mimeType?.startsWith("video/") != true) return false
    // A single video carries the ID of the post itself, and a slideshow the number of its album.
    val media = sourceId.substringAfter("Instagram:", "")
    val isPost = media.isNotEmpty() && (InstagramPhotoPost.shortcode(url).orEmpty().startsWith(media) || media.all(Char::isDigit))
    return !isPost
}
