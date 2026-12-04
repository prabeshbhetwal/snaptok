package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test

class OpenHttpsAndPlaylistLinkTest {
    @Test fun acceptsPublicHttpsMediaSitesAndStripsTrackingParams() {
        val vimeo = VideoLink.parse("https://vimeo.com/76979871?utm_source=share&fbclid=abc123", allowAnyHttps = true)
        assertEquals("https://vimeo.com/76979871", vimeo.url)
        assertEquals("Vimeo", videoPlatform(vimeo.url))

        val soundcloud = VideoLink.parse("https://soundcloud.com/artist/track-name?si=xyz", allowAnyHttps = true)
        assertEquals("https://soundcloud.com/artist/track-name", soundcloud.url)
        assertEquals("SoundCloud", videoPlatform(soundcloud.url))

        val bluesky = VideoLink.parse("https://bsky.app/profile/handle.bsky.social/post/3kxyz", allowAnyHttps = true)
        assertEquals("Bluesky", videoPlatform(bluesky.url))

        val generic = VideoLink.parse("https://media.example.org/watch/clip-42?hd=1&gclid=99", allowAnyHttps = true)
        assertEquals("https://media.example.org/watch/clip-42?hd=1", generic.url)
        assertEquals("Other HTTPS", videoPlatform(generic.url))
    }

    @Test fun blocksPrivateIpsLocalhostNonHttpsAndUnsafePaths() {
        val blocked = listOf(
            "http://example.org/video.mp4",
            "https://127.0.0.1/video.mp4",
            "https://192.168.1.10/video.mp4",
            "https://10.0.0.1/video.mp4",
            "https://[::1]/video.mp4",
            "https://2130706433/video.mp4",
            "https://0x7f000001/video.mp4",
            "https://localhost/video.mp4",
            "https://router.local/video.mp4",
            "https://service.internal/video.mp4",
            "https://site.test/video.mp4",
            "https://user:pass@example.org/video.mp4",
            "https://example.org:8443/video.mp4",
            "https://example.org/../secret",
            "https://example.org/%2e%2e/secret",
        )
        for (candidate in blocked) {
            try {
                VideoLink.parse(candidate, allowAnyHttps = true, allowPlaylists = true)
                fail("Unsafe URL should have been rejected: $candidate")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test fun parsesAndDetectsYoutubeAndSoundcloudPlaylistsWhenEnabled() {
        val ytPlaylist = VideoLink.parse(
            "https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf&si=track",
            allowAnyHttps = true,
            allowPlaylists = true,
        )
        assertEquals("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", ytPlaylist.url)
        assertTrue(VideoLink.isPlaylistUrl(ytPlaylist.url))

        val watchWithList = VideoLink.parse(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf",
            allowAnyHttps = true,
            allowPlaylists = true,
        )
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf", watchWithList.url)
        assertTrue(VideoLink.isPlaylistUrl(watchWithList.url))

        val scSet = VideoLink.parse(
            "https://soundcloud.com/artist/sets/chill-mix",
            allowAnyHttps = true,
            allowPlaylists = true,
        )
        assertTrue(VideoLink.isPlaylistUrl(scSet.url))
        assertFalse(VideoLink.isPlaylistUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }
}
