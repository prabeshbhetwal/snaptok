package app.snaptok.core

import app.snaptok.security.PublicNetworkBlockedException
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fake DNS and HTTP only; no live calls. */
class ShareLinkResolverTest {
    private val share = "https://www.instagram.com/share/reel/BAtoken123/"
    private val answers = listOf(byteArrayOf(8, 8, 8, 8), byteArrayOf(8, 8, 4, 4))
    private val publicDns: (String) -> Array<InetAddress> = { host -> answers.map { InetAddress.getByAddress(host, it) }.toTypedArray() }
    private val requested = mutableListOf<String>()
    private val connectedThrough = mutableListOf<List<InetAddress>>()

    private fun resolver(dns: (String) -> Array<InetAddress> = publicDns, reply: (String) -> Pair<Int, String?>) =
        ShareLinkResolver(dns) { url, approved ->
            requested += url.toString()
            connectedThrough += approved
            reply(url.toString())
        }

    private fun fails(reply: (String) -> Pair<Int, String?>) =
        assertThrows(ShareLinkException::class.java) { resolver(reply = reply).resolve(share) }

    @Test fun supportedNonShareLinksPassThroughWithoutNetwork() {
        val direct = "https://www.instagram.com/p/Chunk8-jurw/"
        val resolved = resolver { error("no request expected") }.resolve(direct)
        assertEquals(ResolvedLink(VideoLink(direct)), resolved)
        assertEquals(direct, resolved.sourceUrl)
        val tiktok = "https://www.tiktok.com/@author/video/1234567890"
        assertEquals(tiktok, resolver { error("no request expected") }.resolve(tiktok).link.url)
        assertFalse(ShareLinkResolver().needsNetwork("https://www.youtube.com/watch?v=BaW_jenozKc"))
        assertFalse(ShareLinkResolver().needsNetwork("http://www.instagram.com/share/reel/BAtoken123/"))
        assertTrue(ShareLinkResolver().needsNetwork(VideoLink.parse(share).url))
    }

    @Test fun invalidOrNonHttpsInputFailsCleanly() {
        listOf("", "not a url", "http://www.instagram.com/share/reel/BAtoken123/", "https://www.instagram.com/share/reel/x/",
            "https://evil.example/", "https://127.0.0.1/video.mp4", "file:///sdcard/video.mp4").forEach { input ->
            assertThrows(input, ShareLinkException::class.java) { resolver { error("no request expected") }.resolve(input) }
        }
        assertTrue(requested.isEmpty())
    }

    @Test fun shareReelResolvesToItsCodeAndKeepsTheReelKind() {
        val resolved = resolver { 301 to "https://www.instagram.com/reel/Chunk8-jurw/?igsh=abc" }.resolve(share)
        assertEquals("https://www.instagram.com/p/Chunk8-jurw/", resolved.link.url)
        assertEquals(InstagramKind.REEL, resolved.kind)
        assertEquals("https://www.instagram.com/reel/Chunk8-jurw/", resolved.sourceUrl)
        assertFalse(canContainPhotoPost(resolved))
        assertEquals(listOf(share), requested)
    }

    @Test fun connectionsUseOnlyTheGuardCheckedAddresses() {
        resolver { 302 to "/p/DPost_123/" }.resolve(share)
        assertEquals(listOf(publicDns("www.instagram.com").toList()), connectedThrough)
    }

    @Test fun redirectKindWinsOverTheShareSegment() {
        val post = resolver { 302 to "/p/DPost_123/" }.resolve("https://www.instagram.com/share/reel/BAother/")
        assertEquals(ResolvedLink(VideoLink("https://www.instagram.com/p/DPost_123/"), InstagramKind.POST), post)
        assertTrue(canContainPhotoPost(post))
        val reel = resolver { 302 to "https://instagram.com/creator/reel/DReel_123/" }.resolve("https://www.instagram.com/share/p/BAother/")
        assertEquals(InstagramKind.REEL, reel.kind)
        val escaped = resolver { 302 to "/reel/%44Reel_123/" }.resolve(share)
        assertEquals("https://www.instagram.com/p/DReel_123/", escaped.link.url)
    }

    @Test fun loginWallNextNamesThePostWithoutAnotherRequest() {
        val resolved = resolver { 302 to "https://www.instagram.com/accounts/login/?next=%2Freel%2FDReel_9%2F%3Figsh%3Dx" }.resolve(share)
        assertEquals("https://www.instagram.com/p/DReel_9/", resolved.link.url)
        assertEquals(InstagramKind.REEL, resolved.kind)
        assertEquals(1, requested.size)
        val same = resolver { 302 to "/accounts/login/?next=%2Fp%2FDPost_1%2F&next=%2Fp%2FDPost_1%2F" }.resolve(share)
        assertEquals(InstagramKind.POST, same.kind)
    }

    @Test fun invalidConflictingOrMissingLoginNextFailsFast() {
        listOf("%2F%2Fevil.example%2Fp%2FX%2F", "%2Fexplore%2F", "%2Fp%2FDPost_1%2F&next=%2Freel%2FDReel_2%2F", "")
            .forEach { next ->
                requested.clear()
                fails { 302 to "/accounts/login/?next=$next" }
                assertEquals(next, 1, requested.size)
            }
        requested.clear()
        fails { 302 to "/accounts/login/" }
        assertEquals(1, requested.size)
    }

    @Test fun redirectsToOtherInstagramRoutesFailFast() {
        listOf("/", "/explore/", "/stories/someone/123/", "/someone/", "/share/reels/").forEach { location ->
            requested.clear()
            fails { 302 to location }
            assertEquals(location, 1, requested.size)
        }
    }

    @Test fun validatesRelativePathsBeforeResolutionAndNormalizesShareHops() {
        val chained = resolver { if (it == share) 307 to "/share/p/%42Anext1/" else 302 to "/p/DSaved1/" }.resolve(share)
        assertEquals("https://www.instagram.com/p/DSaved1/", chained.link.url)
        fails { 302 to "../../../p/DSaved1/" }
        fails { 302 to "/accounts/login/?next=%2Fp%2FDPost_1%2F&%6eext=%2Freel%2FDReel_2%2F" }
    }

    @Test fun followsShareChainsOnlyWithinTheHopLimit() {
        val chained = resolver { if (it == share) 307 to "/share/p/BAnext1/" else 308 to "/tv/DTv_1/" }.resolve(share)
        assertEquals(ResolvedLink(VideoLink("https://www.instagram.com/p/DTv_1/"), InstagramKind.TV), chained)
        requested.clear()
        fails { 302 to "/share/reel/BAloop1/" }
        assertEquals(4, requested.size)
    }

    @Test fun rejectsRedirectsOffInstagramOrOffHttpsBeforeConnecting() {
        listOf("https://evil.example/p/X/", "//instagram.com.evil.example/p/X/", "http://www.instagram.com/p/X/",
            "https://user@www.instagram.com/p/X/", "https://www.instagram.com:443/p/X/", "https://www.instagram.com:8443/p/X/",
            "/p/X%2F..%2F/", "/p/X%EF%BC%8E/", "javascript:alert(1)").forEach { location ->
            requested.clear()
            fails { 301 to location }
            assertEquals(location, listOf(share), requested)
        }
    }

    @Test fun privateDnsAnswersAreBlockedBeforeAnyRequest() {
        val mixed: (String) -> Array<InetAddress> = {
            arrayOf(InetAddress.getByAddress(it, byteArrayOf(8, 8, 8, 8)), InetAddress.getByAddress(it, byteArrayOf(127, 0, 0, 1)))
        }
        assertThrows(PublicNetworkBlockedException::class.java) { resolver(dns = mixed) { error("blocked") }.resolve(share) }
        assertTrue(requested.isEmpty())
    }

    @Test fun rateLimitsAreFinalAndOtherTemporaryAnswersRetryable() {
        assertFalse(fails { 429 to null }.retryable)
        assertTrue(fails { 503 to null }.retryable)
        assertFalse(fails { 200 to null }.retryable)
        fails { 302 to null }
        fails { 302 to "/p/" + "a".repeat(2_100) }
        assertNull(ResolvedLink(VideoLink(share)).kind)
    }
}
