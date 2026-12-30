package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test

class VideoLinkTest {
    @Test fun extractsCanonicalLinkFromShareText() {
        assertEquals("https://www.tiktok.com/@author/video/1234567890", VideoLink.parse("Watch this https://www.tiktok.com/@author/video/1234567890?is_from_webapp=1&sender_device=pc").url)
    }
    @Test fun acceptsShortLinksAndPunctuation() {
        assertEquals("https://vm.tiktok.com/ZXabc123/", VideoLink.parse("Try (https://vm.tiktok.com/ZXabc123/).").url)
        assertEquals("https://www.tiktok.com/t/ZXabc123/", VideoLink.parse("https://www.tiktok.com/t/ZXabc123/").url)
    }
    @Test fun canonicalisesMobileAndHttp() {
        assertEquals("https://www.tiktok.com/@author/video/1234567890", VideoLink.parse("http://m.tiktok.com/@author/video/1234567890/").url)
    }
    @Test fun rejectsSpoofedHostsAndCredentials() {
        listOf("https://www.tiktok.com.evil.test/@a/video/123456789", "https://tiktok.com@evil.test/@a/video/123456789", "https://evil@www.tiktok.com/@a/video/123456789", "https://www.tiktok.com:8080/@a/video/123456789", "file:///sdcard/video.mp4").forEach(::reject)
    }
    @Test fun rejectsProfilesAndLive() {
        listOf("https://www.tiktok.com/@a", "https://www.tiktok.com/@a/live", "https://example.com/video.mp4", "").forEach(::reject)
    }
    @Test fun rejectsMultipleDifferentVideosButAcceptsRepeatedLink() {
        reject("https://vm.tiktok.com/one/ https://vm.tiktok.com/two/")
        assertEquals("https://vm.tiktok.com/one/", VideoLink.parse("https://vm.tiktok.com/one/ https://vm.tiktok.com/one/").url)
    }
    @Test fun rejectsOverlongAndEncodedPaths() {
        reject("x".repeat(16385))
        reject("https://www.tiktok.com/@a/video/123456789%2f..")
        reject("https://www.tiktok.com/@../video/123456789")
        reject("https://www.tiktok.com/@./video/123456789")
        reject("https://www.facebook.com/../videos/123456789/")
    }
    @Test fun normalisesXAndTwitterPostAliases() {
        assertEquals("https://x.com/i/status/1234567890", VideoLink.parse("https://twitter.com/user/status/1234567890?s=20").url)
        assertEquals("https://x.com/i/status/1234567890", VideoLink.parse("https://x.com/i/web/status/1234567890").url)
        assertEquals("https://x.com/i/status/1234567890/video/2", VideoLink.parse("https://mobile.twitter.com/user/status/1234567890/video/2").url)
    }
    @Test fun rejectsXProfilesAndLookalikeDomains() {
        listOf("https://x.com/user", "https://x.com.evil.test/user/status/1234567890", "https://twitter.com@evil.test/user/status/1234567890", "https://t.co/whatever").forEach(::reject)
    }
    @Test fun instagramAliasesRetainSourceRoutesAndDeduplicateByCode() {
        val reel = "https://www.instagram.com/reel/Chunk8-jurw/"
        val post = "https://www.instagram.com/p/Chunk8-jurw/"
        assertEquals(reel, VideoLink.parse("Look $reel?igsh=tracking").url)
        assertEquals(reel, VideoLink.parse("http://m.instagram.com/reels/Chunk8-jurw/").url)
        assertEquals(post, VideoLink.parse(post).url)
        assertEquals(reel, VideoLink.parse("$reel $post").url)
        assertEquals(listOf(VideoLink(reel)), parseBatch("$reel\n$post").links)
    }
    @Test fun rejectsInstagramProfilesIncompleteStoriesSpoofingAndEncodedPaths() {
        listOf("https://instagram.com/author/", "https://instagram.com/stories/author/1234/",
            "https://instagram.com.evil.test/reel/abc/", "https://evil@instagram.com/p/abc/",
            "https://instagram.com:123/p/abc/", "https://instagram.com/p/abc%2fdef/").forEach(::reject)
    }
    private fun reject(value: String) {
        try { VideoLink.parse(value); fail("Accepted unsupported URL: $value") } catch (_: IllegalArgumentException) { }
    }
}
