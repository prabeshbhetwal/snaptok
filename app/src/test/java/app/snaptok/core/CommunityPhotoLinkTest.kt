package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test

class CommunityPhotoLinkTest {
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
