package app.snaptok.core

import java.net.URI

/** Applies to URLs already validated and canonicalised by VideoLink.parse. */
internal fun canContainPhotoPost(url: String): Boolean {
    val uri = URI(url)
    return when (uri.host) {
        "www.tiktok.com", "vm.tiktok.com", "vt.tiktok.com" -> true
        "x.com" -> "/video/" !in uri.path
        "www.instagram.com" -> uri.path.startsWith("/p/") ||
            (!uri.path.startsWith("/share/reel/") && PlatformRoutes.isInstagramShare(uri.rawPath.orEmpty()))
        "www.youtube.com" -> uri.path.startsWith("/post/")
        else -> false
    }
}

/** Canonical links that go straight to an album adapter without checking native video formats. */
internal fun usesPhotoPostRoute(url: String): Boolean {
    val uri = URI(url)
    return when (uri.host) {
        "www.tiktok.com", "x.com" -> "/photo/" in uri.rawPath
        "www.youtube.com" -> uri.rawPath.startsWith("/post/")
        else -> false
    }
}

/** A resolved reel or IGTV share keeps the video route even though its dedup key is `/p/CODE/`. */
internal fun canContainPhotoPost(resolved: ResolvedLink): Boolean =
    (resolved.kind == null || resolved.kind == InstagramKind.POST) && canContainPhotoPost(resolved.link.url)
