package app.snaptok.download

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PostPreviewTest {
    private val url = "https://www.youtube.com/watch?v=abcdefghijk"

    @Test fun readsOnlyReportedValuesAndSourcePosters() {
        val poster = "https://i.ytimg.com/vi/abcdefghijk/default.jpg"
        val video = JSONObject().put("channel", "Artist").put("duration", 71.5).put("filesize_approx", 1807700L).put("thumbnail", poster)
        val result = postPreview(url, video)
        assertEquals("Artist", result.creator)
        assertEquals(71L, result.durationSeconds)
        assertEquals(1807700L, result.estimatedBytes)
        assertEquals(poster, result.thumbnail)
        assertNull(postPreview("https://example.org/media", video).thumbnail)
        assertNull(postPreview(url, video.put("thumbnail", "https://i.ytimg.com.example.org/placeholder")).thumbnail)
        assertNull(postPreview(url, JSONObject()).estimatedBytes)
    }
}
