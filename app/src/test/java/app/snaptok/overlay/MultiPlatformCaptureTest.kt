package app.snaptok.overlay

import app.snaptok.core.VideoLink
import app.snaptok.core.videoPlatform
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

    @Test fun captureMatchesTheReleased33SourcePackages() {
        val browsers = setOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.sec.android.app.sbrowser",
            "com.sec.android.app.sbrowser.beta", "org.mozilla.firefox", "org.mozilla.firefox_beta",
            "org.mozilla.fenix", "org.mozilla.focus", "com.brave.browser", "com.microsoft.emmx",
            "com.opera.browser", "com.opera.gx", "com.vivaldi.browser", "com.duckduckgo.mobile.android",
            "company.thebrowser.arc", "com.kiwibrowser.browser",
        )
        val native = setOf(
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill.go",
            "com.google.android.youtube", "com.google.android.apps.youtube.music", "app.revanced.android.youtube",
            "com.instagram.android", "com.twitter.android", "com.reddit.frontpage", "com.facebook.katana", "com.facebook.lite",
            "tv.twitch.android.app", "com.pinterest", "com.instagram.barcelona", "xyz.blueskyweb.app",
        )
        assertEquals(browsers + native, CurrentPostRules.packages)
        assertEquals(33, CurrentPostRules.profiles.sumOf { it.packages.size })
        for (pkg in browsers + native) {
            assertEquals(pkg, pkg in browsers, CurrentPostRules.profileFor(pkg)?.isBrowser)
            assertEquals(pkg, pkg in browsers, CurrentPostRules.browserUrlBarIdsFor(pkg).isNotEmpty())
        }
        for (pkg in CurrentPostRules.systemShareSheetPackages + "other.app") {
            assertNull(CurrentPostRules.profileFor(pkg))
            assertTrue(CurrentPostRules.browserUrlBarIdsFor(pkg).isEmpty())
        }
    }

    @Test fun clipboardLinksMustMatchTheirNativeSourceAndSettings() {
        val examples = mapOf(
            "TikTok" to "https://vt.tiktok.com/ZSbQFueH8/",
            "YouTube" to "https://youtu.be/abcdefghijk",
            "Instagram" to "https://instagram.com/reel/Abc123/",
            "X" to "https://twitter.com/name/status/12345678",
            "Reddit" to "https://redd.it/Abc123",
            "Facebook" to "https://fb.watch/Abc123/",
            "Twitch" to "https://twitch.tv/videos/12345678",
            "Pinterest" to "https://pin.it/Abc123",
            "Threads" to "https://www.threads.com/@name/post/Abc123",
            "Bluesky" to "https://bsky.app/profile/example.org/post/abc123",
        )
        for (pkg in CurrentPostRules.packages) {
            for ((name, link) in examples) {
                val actual = CurrentPostRules.freshLink(link, 1001, 1000, 1100, pkg, allowAnyHttps = true)
                val expected = if (CurrentPostRules.profileFor(pkg)?.name == name) VideoLink.parse(link, true).url else null
                assertEquals("$pkg / $name", expected, actual)
            }
        }
        val playlist = "https://www.youtube.com/playlist?list=PLabcdefghijk"
        val youtube = "com.google.android.youtube"
        assertNull(CurrentPostRules.freshLink(playlist, 1001, 1000, 1100, youtube))
        assertEquals(playlist, CurrentPostRules.freshLink(playlist, 1001, 1000, 1100, youtube, allowPlaylists = true))
        assertNull(CurrentPostRules.freshLink(examples["Pinterest"], 1001, 1000, 1100, "com.pinterest"))
        assertNull(CurrentPostRules.freshLink("https://other.x.com/posts", 1001, 1000, 1100, "com.twitter.android", true))
    }

    @Test fun browserRequiresOneCompleteAddressAndHonorsWebsiteAndPlaylistChoices() {
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk",
            CurrentPostRules.extractBrowserUrl("youtu.be/%61bcdefghijk", allowAnyHttps = false))
        assertEquals("https://vimeo.com/76979871", CurrentPostRules.extractBrowserUrl("vimeo.com/76979871?utm_source=x"))
        assertNull(CurrentPostRules.extractBrowserUrl("vimeo.com/76979871", allowAnyHttps = false))
        assertNull(CurrentPostRules.extractBrowserUrl("youtube.com/playlist?list=PLabcdefghijk", allowPlaylists = false))
        for (text in listOf(
            "localhost:8080/secret", "search query with spaces", "Search\nhttps://example.org/video",
            "https://example.org/page?q=https://example.org/elsewhere", "https://example.org/file…", "https://example.org/p...",
            "data:text/plain,https://example.org/file", "https://example.org/page<https://example.org/file",
            "https://user@example.org/video", "https://example.org/" + "a".repeat(4096),
        )) assertNull(text, CurrentPostRules.extractBrowserUrl(text))
    }

    @Test fun recognisedEnglishActionsStayWithinTheirOwnProfile() {
        val instagram = CurrentPostRules.profileFor("com.instagram.android")
        val tiktok = CurrentPostRules.profileFor("com.ss.android.ugc.trill")
        val browser = CurrentPostRules.profileFor("com.android.chrome")
        assertTrue(CurrentPostRules.isShare("Share reel 21 shares", instagram))
        assertTrue(CurrentPostRules.isShare("Send reel", instagram))
        assertFalse(CurrentPostRules.isShare("Share reel 21 shares", tiktok))
        assertFalse(CurrentPostRules.isShare("Share", browser))
        assertFalse(CurrentPostRules.isCopy("Copy link", browser))
        assertFalse(CurrentPostRules.isCopy("Copy URL", instagram))
    }

    @Test fun regionalPinsStayWithinThePinterestDomainAndWebsitePreference() {
        val pin = "https://au.pinterest.com/pin/123456/"
        fun read(url: String, websites: Boolean = true) =
            CurrentPostRules.freshLink(url, 1001, 1000, 1100, "com.pinterest", allowAnyHttps = websites)
        assertEquals(pin, read(pin))
        for (host in listOf("m.pinterest.com", "www.pinterest.com.au", "pinterest.co.uk", "www.pinterest.de",
            "pinterest.fr", "www.pinterest.ca", "www.pinterest.jp", "pinterest.co.nz")
        ) {
            val url = "https://$host/pin/summer--123456/"
            assertEquals(url, read(url))
            assertEquals("Pinterest", videoPlatform(url))
            assertNull(read(url, websites = false))
        }
        assertNull(read(pin, websites = false))
        assertNull(read("https://pinterest.com.au/pin/settings/"))
        assertNull(read("https://www.pinterest.com/settings/"))
        assertNull(read("https://www.pinterest.com.au.example.org/pin/123456/"))
        assertNull(read("https://pinterest.example/pin/123456/"))
        assertNull(read("https://au.pinterest.com/settings/"))
        assertNull(read("https://au.pinterest.com.example.org/pin/123456/"))
        assertNull(read("https://other.pinterest.com/pin/123456/"))
    }

    @Test fun translatedShareSubjectsMustBelongToTheActiveApp() {
        val tiktok = CurrentPostRules.profileFor("com.zhiliaoapp.musically")
        val instagram = CurrentPostRules.profileFor("com.instagram.android")
        val youtube = CurrentPostRules.profileFor("com.google.android.youtube")
        val x = CurrentPostRules.profileFor("com.twitter.android")
        assertTrue(CurrentPostRules.isShare("Compartir reel 21", instagram, "es"))
        assertFalse(CurrentPostRules.isShare("Compartir reel 21", tiktok, "es"))
        assertTrue(CurrentPostRules.isShare("Compartir short", youtube, "es"))
        assertFalse(CurrentPostRules.isShare("Compartir short", instagram, "es"))
        assertFalse(CurrentPostRules.isShare("Partager la vidéo 12,4K partages", x, "fr"))
        assertFalse(CurrentPostRules.isShare("Foto teilen", youtube, "de"))
        assertFalse(CurrentPostRules.isShare("投稿を共有", youtube, "ja"))
        assertTrue(CurrentPostRules.isShare("投稿を共有", x, "ja"))
        assertTrue(CurrentPostRules.isShare("シェア 2.5万", youtube, "ja"))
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
        for (safe in listOf("https://example.org/video/%E3%83%86%E3%82%B9%E3%83%88", "https://example.org/watch/my%20clip")) {
            assertEquals(safe, CurrentPostRules.extractBrowserUrl(safe))
        }
        listOf(
            "https://example.org/%2e%2e/secret",
            "https://example.org/a%2fb",
            "https://example.org/a%5cb",
            "https://example.org/a%2520b",
            "https://example.org/a%00b",
            "https://www.tiktok.com/@creator/video/123%204",
        ).forEach { unsafe ->
            assertNull(unsafe, manualLink(unsafe))
            assertNull(unsafe, CurrentPostRules.extractBrowserUrl(unsafe))
        }
    }
}
