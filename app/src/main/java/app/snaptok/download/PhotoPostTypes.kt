package app.snaptok.download

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI

open class PhotoPostException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class PhotoHttpException(val status: Int, private val source: String = "TikTok", val soundtrack: Boolean = false) :
    IOException("HTTP Error $status: $source could not deliver the requested resource.") {
    val blocked get() = status == 401 || status == 403 || status == 429 || status == 451
    fun forSoundtrack() = PhotoHttpException(status, source, soundtrack = true)
}
internal const val RETRY_WITHOUT_MUSIC_GUIDANCE = "Open Download details and choose Retry without music."
internal const val PHOTO_BROWSER_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"

internal class PhotoSoundtrackException(description: String, val retryable: Boolean = false, cause: Throwable? = null) :
    PhotoPostException("$description $RETRY_WITHOUT_MUSIC_GUIDANCE", cause)

internal class PhotoSoundtrackTimeoutException(cause: SocketTimeoutException) :
    SocketTimeoutException("The slideshow soundtrack download timed out.") {
    init { initCause(cause) }
}

/** [itemIds] holds the source id of each image, if the source gives its images ids of their own. */
data class PhotoPost(val id: String, val title: String, val creator: String, val caption: String, val images: List<List<String>>,
    val soundtrackUrls: List<String> = emptyList(), val itemIds: List<String> = emptyList())

internal enum class PhotoSource(val title: String, val referer: String) {
    TIKTOK("TikTok", "https://www.tiktok.com/"),
    X("X", "https://x.com/"),
    INSTAGRAM("Instagram", "https://www.instagram.com/"),
    YOUTUBE("YouTube", "https://www.youtube.com/");

    fun acceptsMedia(value: String): Boolean = when (this) {
        TIKTOK -> PhotoMetadata.mediaURL(value)
        X -> XPhotoPost.mediaUrl(value)
        INSTAGRAM -> isInstagramPhotoMedia(value)
        YOUTUBE -> YouTubePhotoPost.mediaUrl(value)
    }
}

internal fun isInstagramPhotoMedia(value: String): Boolean = runCatching {
    val uri = URI(value)
    val host = uri.host?.lowercase().orEmpty()
    uri.scheme == "https" && uri.port == -1 && uri.rawUserInfo == null && uri.rawFragment == null &&
        uri.rawPath.startsWith("/v/") && (host.endsWith(".cdninstagram.com") ||
            Regex("instagram\\.[a-z0-9-]+(?:\\.fna)?\\.fbcdn\\.net").matches(host))
}.getOrDefault(false)
