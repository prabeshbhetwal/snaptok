package app.snaptok.core

import java.net.URI

/** Applies to URLs already validated and canonicalised by VideoLink.parse. */
internal fun canContainPhotoPost(url: String): Boolean {
    val uri = URI(url)
    return when (uri.host) {
        "www.tiktok.com", "vm.tiktok.com", "vt.tiktok.com", "x.com" -> "/video/" !in uri.path
        "www.instagram.com" -> uri.path.startsWith("/p/")
        "www.youtube.com" -> uri.path.startsWith("/post/")
        else -> false
    }
}
