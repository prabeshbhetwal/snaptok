package app.snaptok.overlay

import app.snaptok.core.VideoLink
import org.junit.Assert.*
import org.junit.Test

class MultiPlatformCaptureTest {
    private fun manualLink(input: String) = runCatching { VideoLink.parse(input, allowAnyHttps = true).url }.getOrNull()

    @Test fun explicitShareKeepsSupportForLinksFromBrowsers() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", manualLink("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("https://vimeo.com/76979871", manualLink("https://vimeo.com/76979871?utm_source=x"))
        assertNull(manualLink("https://localhost:8080/secret"))
        assertNull(manualLink("search query with spaces"))
    }

    @Test fun captureIsRestrictedToTikTok() {
        assertEquals(setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill.go"), CurrentPostRules.packages)
    }

    @Test fun freshLinkRejectsOtherAppsEvenIfTheLinkItselfIsValid() {
        for (pkg in listOf("com.google.android.youtube", "com.android.chrome", "android", "com.example", null)) {
            assertNull(CurrentPostRules.freshLink("https://vt.tiktok.com/ZSbQFueH8/", 9500L, 9000L, 10000L, pkg))
        }
    }

    @Test fun acceptsValidPercentEncodedOpenHttpsUrlsWhileBlockingTraversalAndDoubleEncoding() {
        assertEquals(
            "https://example.org/video/%E3%83%86%E3%82%B9%E3%83%88",
            manualLink("https://example.org/video/%E3%83%86%E3%82%B9%E3%83%88"),
        )
        assertEquals(
            "https://example.org/watch/my%20clip",
            manualLink("https://example.org/watch/my%20clip"),
        )
        listOf(
            "https://example.org/%2e%2e/secret",
            "https://example.org/a%2fb",
            "https://example.org/a%5cb",
            "https://example.org/a%2520b",
            "https://example.org/a%00b",
            "https://www.tiktok.com/@creator/video/123%204",
        ).forEach { unsafe ->
            assertNull(unsafe, manualLink(unsafe))
        }
    }
}
