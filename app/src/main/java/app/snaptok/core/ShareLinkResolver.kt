package app.snaptok.core

import app.snaptok.security.PublicNetworkGuard
import app.snaptok.security.fetchShareRedirect
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Locale

enum class InstagramKind(val segment: String) { POST("p"), REEL("reel"), TV("tv") }

/**
 * [link] is the canonical dedup key (Instagram posts and reels share `/p/CODE/`). [kind] is the
 * post type the share redirect actually named; null when no redirect was needed or it is unknown.
 */
data class ResolvedLink(val link: VideoLink, val kind: InstagramKind? = null) {
    /** Kind-preserving public URL for extraction; equals [link] when [kind] is unknown. */
    val sourceUrl: String
        get() = kind?.let { link.url.replaceFirst("https://www.instagram.com/p/", "https://www.instagram.com/${it.segment}/") }
            ?: link.url
}

class ShareLinkException(message: String, val retryable: Boolean = false) : IOException(message)

/**
 * Turns a [VideoLink] URL into the post it names. Only Instagram share links need the network;
 * every other supported link returns canonicalised without I/O. Each hop must be HTTPS on an
 * Instagram host whose DNS answers are all public, and the connection may reach only those
 * answers. A redirect must lead to a post, a login wall naming one, or another share link; bodies
 * are never read and hops are bounded.
 */
class ShareLinkResolver internal constructor(
    private val dns: (String) -> Array<InetAddress>,
    private val connect: (URL, List<InetAddress>) -> Pair<Int, String?>,
) {
    constructor() : this(InetAddress::getAllByName, ::fetchShareRedirect)

    fun needsNetwork(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val path = uri.rawPath.orEmpty()
        return isInstagramHttps(uri) && !isUnsafeLinkPath(path) && PlatformRoutes.isInstagramShare(normalizeUnreservedEscapes(path))
    }

    /** Blocking; call off the main thread. Throws [ShareLinkException], or an IOException from the public-network guard. */
    fun resolve(url: String): ResolvedLink {
        val link = runCatching { VideoLink.parse(url, allowAnyHttps = true, allowPlaylists = true) }.getOrNull()
            ?.takeIf { url.startsWith("https://", ignoreCase = true) }
            ?: throw ShareLinkException("This is not a supported public HTTPS link.")
        if (!needsNetwork(link.url)) return ResolvedLink(link)
        var current = URI(link.url)
        repeat(MAX_HOPS) {
            val approved = PublicNetworkGuard.requirePublicHost(current.host.lowercase(Locale.ROOT), dns)
            val location = redirectLocation(current, approved)
            val next = try {
                val target = URI.create(location)
                if (isUnsafeLinkPath(target.rawPath.orEmpty())) throw ShareLinkException(INVALID_REDIRECT)
                current.resolve(target)
            } catch (_: IllegalArgumentException) {
                throw ShareLinkException(INVALID_REDIRECT)
            }
            if (!isInstagramHttps(next)) throw ShareLinkException("Instagram redirected this share link outside Instagram.")
            postAt(next)?.let { return it }
            if (!needsNetwork(next.toString())) throw ShareLinkException(NO_POST)
            current = next
        }
        throw ShareLinkException("This Instagram share link redirected too many times.")
    }

    private fun redirectLocation(uri: URI, approved: List<InetAddress>): String {
        val (status, location) = connect(uri.toURL(), approved)
        return when (status) {
            301, 302, 303, 307, 308 -> location?.takeIf { it.isNotBlank() && it.length <= MAX_LOCATION_LENGTH }
                ?: throw ShareLinkException(INVALID_REDIRECT)
            429 -> throw ShareLinkException("Instagram is limiting requests. Wait a while before trying this link again.")
            in retryableStatus -> throw ShareLinkException("Instagram is not answering right now. Try again later.", retryable = true)
            else -> throw ShareLinkException("$NO_POST (HTTP $status)")
        }
    }

    /** A direct post route, or a login wall whose single `next` names one; null for another share hop. */
    private fun postAt(uri: URI): ResolvedLink? {
        val rawPath = uri.rawPath.orEmpty()
        if (isUnsafeLinkPath(rawPath)) throw ShareLinkException("Instagram redirected this share link to an unsafe address.")
        val path = normalizeUnreservedEscapes(rawPath)
        val target = PlatformRoutes.instagramPost(path)
            ?: if (path == "/accounts/login" || path == "/accounts/login/") {
                loginNext(uri)?.let(PlatformRoutes::instagramPost) ?: throw ShareLinkException(NO_POST)
            } else {
                return null
            }
        return ResolvedLink(VideoLink.parse("https://www.instagram.com/p/${target.second}/"), target.first)
    }

    private fun loginNext(uri: URI): String? {
        val raw = PlatformRoutes.parseQuery(uri.rawQuery, setOf("next"))?.get("next") ?: return null
        val next = runCatching { URLDecoder.decode(raw, UTF_8.name()) }.getOrNull() ?: return null
        if (!next.startsWith("/") || next.startsWith("//")) return null
        val path = next.substringBefore('?').substringBefore('#')
        return path.takeUnless(::isUnsafeLinkPath)?.let(::normalizeUnreservedEscapes)
    }

    private fun isInstagramHttps(uri: URI): Boolean =
        uri.scheme?.lowercase(Locale.ROOT) == "https" && uri.rawUserInfo == null && uri.port == -1 &&
            uri.host?.lowercase(Locale.ROOT) in PlatformRoutes.instagramHosts

    private companion object {
        const val MAX_HOPS = 4
        const val MAX_LOCATION_LENGTH = 2_048
        const val INVALID_REDIRECT = "Instagram returned an invalid redirect for this share link."
        const val NO_POST = "Instagram did not reveal the post behind this share link."
        val retryableStatus = setOf(408, 500, 502, 503, 504)

    }
}
