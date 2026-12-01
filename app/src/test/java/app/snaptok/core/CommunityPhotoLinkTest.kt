package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test

class CommunityPhotoLinkTest {
    @Test fun videoFormatsAreOfferedOnlyForRoutesThatCanUseTheVideoExtractor() {
        fun photoRoute(input: String) = usesPhotoPostRoute(VideoLink.parse(input).url)
        assertTrue(photoRoute("https://www.tiktok.com/@creator/photo/123456789"))
        assertTrue(photoRoute("https://twitter.com/creator/status/123456789/photo/2"))
        assertTrue(photoRoute("https://youtube.com/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"))
        assertFalse(photoRoute("https://www.tiktok.com/@creator/video/123456789"))
        assertFalse(photoRoute("https://vt.tiktok.com/Fixture1/"))
        assertFalse(photoRoute("https://x.com/creator/status/123456789"))
        assertFalse(photoRoute("https://x.com/creator/status/123456789/video/1"))
        assertFalse(photoRoute("https://www.instagram.com/p/Fixture1/"))
        assertFalse(photoRoute("https://youtu.be/aqz-KE-bpKQ"))
    }

    @Test fun tiktokVideoFormCanRetainPhotoPreferences() {
        assertTrue(canContainPhotoPost(VideoLink.parse("https://www.tiktok.com/@creator/video/123456789").url))
        assertFalse(canContainPhotoPost(VideoLink.parse("https://x.com/creator/status/123456789/video/1").url))
    }

    @Test fun youtubeCommunityPostKeepsItsExactIdAndDropsTracking() {
        val path = "/post/UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"
        assertEquals("https://www.youtube.com$path", VideoLink.parse("https://m.youtube.com$path?si=ref").url)
        assertTrue(canContainPhotoPost("https://www.youtube.com$path"))
        assertFalse(canContainPhotoPost(VideoLink.parse("https://youtu.be/aqz-KE-bpKQ").url))
        listOf("https://youtu.be$path", "https://www.youtube.com/post/invalid", "https://youtube.com.evil.test$path").forEach {
            assertThrows(IllegalArgumentException::class.java) { VideoLink.parse(it) }
        }
    }
}
