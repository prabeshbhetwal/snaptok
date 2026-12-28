package app.snaptok.core

import org.junit.Assert.*
import org.junit.Test

class VideoQualityTest {
    @Test fun portraitQualityUsesShortEdgeAndIgnoresAudioOnlyFormats() {
        val formats = listOf(
            VideoFormat("mp4", 1920, true, true, 1080),
            VideoFormat("mp4", 1080, true, true, 1920),
            VideoFormat("mp4", 1280, true, true, 720),
            VideoFormat("webm", 2160, true, true, 3840),
            VideoFormat("mp4", 0, false, true)
        )
        assertEquals(listOf(2160, 1080, 720), VideoQuality.heights(formats))
    }
    @Test fun offersSeparateVideoResolutionsNowThatMergingIsSupported() {
        assertEquals(listOf(1080, 720), VideoQuality.heights(listOf(VideoFormat("mp4", 1080, true, false), VideoFormat("mp4", 720, true, true))))
    }
    @Test fun supportsSourcesThatAreActuallySilent() {
        assertEquals(listOf(480), VideoQuality.heights(listOf(VideoFormat("mp4", 480, true, false))))
        val choices = VideoQuality.SELECTOR.split("/")
        assertEquals("bestvideo*", choices.last())
        // Every earlier choice carries sound, so a silent stream is only used when nothing else exists.
        assertTrue(choices.dropLast(1).all { "+bestaudio" in it || "[acodec!=?none]" in it })
    }
    @Test fun unknownCodecMetadataOnXDoesNotHideValidMp4Qualities() {
        val direct = VideoQuality.format("mp4", 720, 720, null, null)
        val separateVideo = VideoQuality.format("mp4", 1080, 1080, "avc1", "none")
        val audioOnly = VideoQuality.format("mp4", 0, 0, "none", "aac")
        assertEquals(listOf(1080, 720), VideoQuality.heights(listOf(direct, separateVideo, audioOnly)))
        assertTrue(VideoQuality.SELECTOR.contains("[vcodec!=?none]"))
    }
    @Test fun qualityPreferenceDoesNotUpscaleOrRequireAnUnavailableExactFormat() {
        assertEquals("res:720", VideoQuality.sort(720).split(",")[1])
        assertEquals("res", VideoQuality.sort(0).split(",")[1])
        // No size filter: yt-dlp takes the smallest size above the limit when nothing fits it.
        assertFalse("height" in VideoQuality.SELECTOR || "width" in VideoQuality.SELECTOR)
    }
    @Test fun resolutionIsComparedBeforeThePreferenceOfTheSourceAndTheContainer() {
        for (height in VideoQuality.defaults) {
            val order = VideoQuality.sort(height).split(",").map { it.substringBefore(":").trimStart('+') }
            assertEquals(listOf("hasvid", "res", "fps", "preference", "vext", "hasaud", "vcodec"), order)
        }
    }
    @Test fun wholePostIsNeverCombinedWithOneOfItsItems() {
        val post = AvailableQualities("url", "Post", emptyList(), listOf(
            MediaChoice(1, "Whole post", position = null), MediaChoice(0, "First", position = 1), MediaChoice(2, "Second")))
        assertEquals(setOf(0), post.select(setOf(1), 0, true))
        assertEquals(setOf(0, 2), post.select(setOf(0), 2, true))
        assertEquals(setOf(1), post.select(setOf(0, 2), 1, true))
        assertEquals(setOf(1), post.selectAll())
        val playlist = post.copy(items = listOf(MediaChoice(1, "One"), MediaChoice(2, "Two")))
        assertEquals(setOf(1, 2), playlist.selectAll())
        assertEquals(setOf(1, 2), playlist.select(setOf(1), 2, true))
        assertEquals(setOf(2), playlist.select(setOf(1, 2), 1, false))
    }
    @Test fun equalSizesPreferH264() {
        for (height in VideoQuality.defaults) assertEquals("+vcodec:h264", VideoQuality.sort(height).substringAfterLast(","))
    }
}
