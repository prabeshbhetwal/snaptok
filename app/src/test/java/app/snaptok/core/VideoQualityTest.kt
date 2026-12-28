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
        for (height in VideoQuality.defaults) {
            val choices = VideoQuality.selector(height).split("/")
            assertEquals("bestvideo", choices.last())
            // Every earlier choice carries sound, so a silent stream is only used when nothing else exists.
            assertTrue(choices.dropLast(1).all { "+bestaudio" in it || "[acodec!=?none]" in it })
        }
    }
    @Test fun unknownCodecMetadataOnXDoesNotHideValidMp4Qualities() {
        val direct = VideoQuality.format("mp4", 720, 720, null, null)
        val separateVideo = VideoQuality.format("mp4", 1080, 1080, "avc1", "none")
        val audioOnly = VideoQuality.format("mp4", 0, 0, "none", "aac")
        assertEquals(listOf(1080, 720), VideoQuality.heights(listOf(direct, separateVideo, audioOnly)))
        assertTrue(VideoQuality.selector(0).contains("[vcodec!=?none]"))
    }
    @Test fun qualityPreferenceDoesNotUpscaleOrRequireAnUnavailableExactFormat() {
        assertEquals("res:720", VideoQuality.sort(720).substringBefore(","))
        assertEquals("res", VideoQuality.sort(0).substringBefore(","))
        assertFalse(VideoQuality.selector(720).contains("[height=720]"))
        // The last group with sound has no size filter, so a source without this size still downloads.
        assertTrue(VideoQuality.selector(720).split("/").contains("bestvideo+bestaudio"))
    }
    @Test fun resolutionIsComparedBeforeTheContainer() {
        val choices = VideoQuality.selector(0).split("/")
        fun step(choice: String) = Regex("\\[height>=([0-9]+)]").find(choice)?.groupValues?.get(1)?.toInt() ?: 0
        assertEquals(choices.map(::step).sortedDescending(), choices.map(::step))
        val webmAt2160 = choices.first { it.startsWith("bestvideo[ext=webm]") && step(it) in 1441..2160 }
        val mp4At1440 = choices.first { it.startsWith("bestvideo[ext=mp4]") && step(it) <= 1440 }
        assertTrue(choices.indexOf(webmAt2160) < choices.indexOf(mp4At1440))
    }
    @Test fun standardSizesOfOneVideoNeverShareAStep() {
        val steps = Regex("\\[height>=([0-9]+)]").findAll(VideoQuality.selector(0)).map { it.groupValues[1].toInt() }.toSet()
        fun step(edge: Int) = steps.filter { it <= edge }.maxOrNull() ?: 0
        // The second list is the shorter edge of the same sizes at 2.4:1.
        for (edges in listOf(VideoQuality.defaults.filter { it > 0 }, listOf(1600, 1066, 800, 533, 355, 266))) {
            assertEquals(edges.size, edges.map(::step).toSet().size)
        }
    }
    @Test fun fixedQualityNeverPrefersALargerVideo() {
        val choices = VideoQuality.selector(1080).split("/").filter { "[height>=" in it }
        assertTrue(choices.isNotEmpty())
        assertTrue(choices.all { "[height<=1080]" in it || "[width<=1080]" in it })
    }
    @Test fun equalSizesPreferH264() {
        for (height in VideoQuality.defaults) assertEquals(listOf("fps", "+vcodec:h264"), VideoQuality.sort(height).split(",").drop(1))
    }
}
