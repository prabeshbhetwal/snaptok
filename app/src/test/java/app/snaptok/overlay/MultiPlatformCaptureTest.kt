package app.snaptok.overlay

import org.junit.Assert.*
import org.junit.Test

class MultiPlatformCaptureTest {
    @Test fun extractsPublicHttpsUrlFromBrowserAddressBars() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            CurrentPostRules.extractBrowserUrl("youtube.com/watch?v=dQw4w9WgXcQ", allowAnyHttps = true),
        )
        assertEquals(
            "https://vimeo.com/76979871",
            CurrentPostRules.extractBrowserUrl("https://vimeo.com/76979871?utm_source=x", allowAnyHttps = true),
        )
        assertNull(CurrentPostRules.extractBrowserUrl("localhost:8080/secret", allowAnyHttps = true))
        assertNull(CurrentPostRules.extractBrowserUrl("search query with spaces", allowAnyHttps = true))
    }

    @Test fun recognisesBrowserAndSocialCaptureProfiles() {
        assertTrue(CurrentPostRules.profileFor("com.android.chrome")?.isBrowser == true)
        assertTrue(CurrentPostRules.profileFor("com.brave.browser")?.isBrowser == true)
        assertEquals("YouTube", CurrentPostRules.profileFor("com.google.android.youtube")?.name)
        assertEquals("Instagram", CurrentPostRules.profileFor("com.instagram.android")?.name)
        assertEquals("X", CurrentPostRules.profileFor("com.twitter.android")?.name)
        assertEquals("Reddit", CurrentPostRules.profileFor("com.reddit.frontpage")?.name)
        assertEquals("TikTok", CurrentPostRules.profileFor("com.zhiliaoapp.musically")?.name)
        assertNull(CurrentPostRules.profileFor("com.example.banking"))
    }

    @Test fun freshLinkAcceptsMultiPlatformLinksWhenSourcePackageIsSupported() {
        val now = 10_000L
        val yt = CurrentPostRules.freshLink(
            text = "https://youtu.be/dQw4w9WgXcQ",
            copiedAt = 9_500L,
            clickedAt = 9_000L,
            now = now,
            sourcePackage = "com.google.android.youtube",
            allowAnyHttps = true,
        )
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", yt)
    }

    @Test fun acceptsValidPercentEncodedOpenHttpsUrlsWhileBlockingTraversalAndDoubleEncoding() {
        assertEquals(
            "https://example.org/video/%E3%83%86%E3%82%B9%E3%83%88",
            CurrentPostRules.extractBrowserUrl("https://example.org/video/%E3%83%86%E3%82%B9%E3%83%88", allowAnyHttps = true),
        )
        assertEquals(
            "https://example.org/watch/my%20clip",
            CurrentPostRules.extractBrowserUrl("https://example.org/watch/my%20clip", allowAnyHttps = true),
        )
        listOf(
            "https://example.org/%2e%2e/secret",
            "https://example.org/a%2fb",
            "https://example.org/a%5cb",
            "https://example.org/a%2520b",
            "https://example.org/a%00b",
            "https://www.tiktok.com/@creator/video/123%204",
        ).forEach { unsafe ->
            assertNull(unsafe, CurrentPostRules.extractBrowserUrl(unsafe, allowAnyHttps = true))
        }
    }
}
