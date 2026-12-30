package app.snaptok.core
import org.junit.Assert.*
import org.junit.Test
class PlatformLinksTest {
    @Test fun twitchClipsAndArchivedVideosHaveDistinctStableShareLinks() {
        val clip = "https://clips.twitch.tv/DistinctClip-123_ABC"
        assertEquals(clip, VideoLink.parse("https://m.twitch.tv/streamer/clip/DistinctClip-123_ABC?tt_medium=android").url)
        assertEquals(clip, VideoLink.parse("https://m.twitch.tv/clip/DistinctClip-123_ABC").url)
        assertEquals(clip, VideoLink.parse(clip).url)
        val vod = VideoLink.parse("https://twitch.tv/videos/40464143?t=3s")
        assertEquals("https://www.twitch.tv/videos/40464143", vod.url)
        assertEquals("Twitch", videoPlatform(clip))
        assertEquals("Twitch", videoPlatform(vod.url))
        listOf("https://twitch.tv/streamer", "https://clips.twitch.tv/embed?clip=123", "https://twitch.tv/videos/foo",
            "https://twitch.tv.evil.test/videos/123", "https://twitch.tv/directory").forEach {
            assertThrows(IllegalArgumentException::class.java) { VideoLink.parse(it) }
        }
    }
    @Test fun normalisesYoutubeAndRejectsPlaylistsProfilesAndSpoofing() {
        val expected = "https://www.youtube.com/watch?v=BaW_jenozKc"
        assertEquals(expected,VideoLink.parse("https://youtu.be/BaW_jenozKc?si=tracking").url)
        assertEquals(expected,VideoLink.parse("https://www.youtube.com/shorts/BaW_jenozKc").url)
        listOf("https://youtube.com/playlist?list=anything","https://youtube.com/@user","https://youtube.com.evil.test/watch?v=BaW_jenozKc","https://evil@youtube.com/watch?v=BaW_jenozKc").forEach { value -> assertThrows(IllegalArgumentException::class.java) { VideoLink.parse(value) } }
    }
    @Test fun acceptsOnlyPostRoutesOnFacebookAndReddit() {
        assertEquals("https://www.facebook.com/watch/?v=12345",VideoLink.parse("https://m.facebook.com/watch/?v=12345&track=1").url)
        assertEquals("https://www.reddit.com/comments/abc123/",VideoLink.parse("https://www.reddit.com/r/videos/comments/abc123/a_video/?utm=tracking").url)
        listOf("https://facebook.com/user","https://reddit.com/r/videos/","https://reddit.com.evil.test/comments/abc123/").forEach { value -> assertThrows(IllegalArgumentException::class.java) { VideoLink.parse(value) } }
    }
    @Test fun keepsExplicitXPhotoAndVideoAttachmentsDistinct() {
        val id = "894001459754180609"
        assertEquals("https://x.com/i/status/$id/photo/4", VideoLink.parse("https://twitter.com/user/status/$id/photo/4?tracking=1").url)
        assertEquals("https://x.com/i/status/$id/video/2", VideoLink.parse("https://x.com/user/status/$id/video/2").url)
        assertThrows(IllegalArgumentException::class.java) { VideoLink.parse("https://x.com/user/status/$id/photo/5") }
    }
    @Test fun batchValidatesAndDeduplicatesBeforeScheduling() {
        assertEquals(1,parseBatch("https://youtu.be/BaW_jenozKc\nhttps://youtube.com/shorts/BaW_jenozKc").links.size)
        assertThrows(IllegalArgumentException::class.java) { parseBatch("https://example.com/video.mp4") }
        assertThrows(IllegalArgumentException::class.java) { parseBatch("") }
    }
    @Test fun batchKeepsGoodLinksAndCountsSkippedOnes() {
        val result = parseBatch("https://youtu.be/BaW_jenozKc\nhttps://example.com/nope\nhttps://youtube.com/@user")
        assertEquals(1,result.links.size)
        assertEquals(2,result.skipped)
        assertEquals(" 2 unsupported links skipped.",result.skippedNote())
        assertEquals("",parseBatch("https://youtu.be/BaW_jenozKc").skippedNote())
    }
    @Test fun acceptsCommonShareShapes() {
        assertEquals("https://www.instagram.com/reel/AbC_123/",VideoLink.parse("https://www.instagram.com/someuser/reel/AbC_123/").url)
        assertEquals("https://www.instagram.com/tv/AbC_123/",VideoLink.parse("https://www.instagram.com/tv/AbC_123/").url)
        assertEquals("https://www.reddit.com/comments/abc123/",VideoLink.parse("https://redd.it/abc123").url)
        assertEquals("https://www.reddit.com/r/videos/s/AbC123xyz/",VideoLink.parse("https://www.reddit.com/r/videos/s/AbC123xyz").url)
        assertEquals("https://www.facebook.com/page/videos/some-title/12345/",VideoLink.parse("https://www.facebook.com/page/videos/some-title/12345/").url)
        assertEquals("https://www.facebook.com/page/videos/12345/",VideoLink.parse("https://web.facebook.com/page/videos/12345").url)
        assertEquals("https://www.youtube.com/watch?v=BaW_jenozKc",VideoLink.parse("https://www.youtube.com/live/BaW_jenozKc?feature=share").url)
        assertEquals("https://www.youtube.com/watch?v=BaW_jenozKc",VideoLink.parse("https://music.youtube.com/watch?v=BaW_jenozKc").url)
        assertEquals("https://www.tiktok.com/@_/video/7312345678901234567",VideoLink.parse("https://m.tiktok.com/v/7312345678901234567.html").url)
    }
}
