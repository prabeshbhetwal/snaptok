package app.snaptok.download

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YouTubePhotoPostTest {
    @Test fun preservesAlbumOrderAndPrefersTheLargestAttachedImageVariant() {
        val firstSmall = "https://yt3.ggpht.com/first=s288"
        val firstLarge = "https://yt3.ggpht.com/first=s1080"
        val second = "https://yt3.ggpht.com/second=s1080"
        val post = YouTubePhotoPost.parse(
            page(thread(post(multi(image(firstSmall to 288, firstLarge to 1080), image(second to 1080))))),
            postId
        ) ?: error("Expected public photo album")
        assertEquals(postId, post.id)
        assertEquals("Public image post", post.title)
        assertEquals("Creator", post.creator)
        assertEquals(listOf(listOf(firstLarge, firstSmall), listOf(second)), post.images)
        assertTrue(post.soundtrackUrls.isEmpty())
    }

    @Test fun supportsAnExactSingleImageButRejectsMissingOrDuplicatePostIdentity() {
        val attachment = image("https://yt3.ggpht.com/one=s640" to 640)
        val expected = thread(post(attachment))
        assertEquals(1, YouTubePhotoPost.parse(page(expected), postId)?.images?.size)
        assertNull(YouTubePhotoPost.parse(page(expected), otherId))
        assertNull(YouTubePhotoPost.parse(page(expected, expected), postId))
    }

    @Test fun rejectsMixedAttachmentsAndAnIncompleteAlbum() {
        val good = image("https://yt3.ggpht.com/one=s640" to 640)
        val foreign = image("https://third-party.invalid/other" to 640)
        val video = JSONObject().put("videoRenderer", JSONObject())
        val poll = JSONObject().put("pollRenderer", JSONObject())
        listOf(multi(good, foreign), multi(good, video), video, poll).forEach { attachment ->
            assertNull(YouTubePhotoPost.parse(page(thread(post(attachment))), postId))
        }
    }

    @Test fun onlyAcceptsSecureFirstPartyImagePaths() {
        assertTrue(YouTubePhotoPost.mediaUrl("https://yt3.ggpht.com/photo=w1080"))
        assertTrue(YouTubePhotoPost.mediaUrl("https://yt3.googleusercontent.com/photo=w1080"))
        assertTrue(YouTubePhotoPost.mediaUrl("https://lh3.googleusercontent.com/photo=w1080"))
        listOf(
            "https://yt3.ggpht.com",
            "http://yt3.ggpht.com/photo",
            "https://yt3.ggpht.com:443/photo",
            "https://yt3.ggpht.com/asset?redirect=other",
            "https://yt3.ggpht.com/photo#fragment",
            "https://yt3.ggpht.com.evil.invalid/photo",
            "https://evil.invalid@yt3.ggpht.com/photo",
            "https://yt3.ggpht.com@evil.invalid/photo",
            "file:///photo",
        ).forEach { assertFalse(it, YouTubePhotoPost.mediaUrl(it)) }
    }

    private fun post(attachment: JSONObject) = JSONObject()
        .put("postId", postId)
        .put("contentText", text("Public image post"))
        .put("authorText", text("Creator"))
        .put("backstageAttachment", attachment)

    private fun text(value: String) = JSONObject()
        .put("runs", JSONArray().put(JSONObject().put("text", value)))

    private fun image(vararg variants: Pair<String, Int>): JSONObject {
        val thumbnails = JSONArray()
        variants.forEach { (url, size) ->
            thumbnails.put(JSONObject().put("url", url).put("width", size).put("height", size))
        }
        return JSONObject().put(
            "backstageImageRenderer", JSONObject().put("image", JSONObject().put("thumbnails", thumbnails))
        )
    }

    private fun multi(vararg items: JSONObject) =
        JSONObject().put("postMultiImageRenderer", JSONObject().put("images", JSONArray(items.toList())))

    private fun thread(post: JSONObject) = JSONObject()
        .put("backstagePostThreadRenderer", JSONObject().put("post", JSONObject().put("backstagePostRenderer", post)))

    private fun page(vararg contents: JSONObject): String {
        val section = JSONObject().put("itemSectionRenderer", JSONObject().put("contents", JSONArray(contents.toList())))
        val rendered = JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray().put(section)))
        val tab = JSONObject().put("tabRenderer", JSONObject().put("content", rendered))
        val data = JSONObject().put(
            "contents", JSONObject().put("twoColumnBrowseResultsRenderer", JSONObject().put("tabs", JSONArray().put(tab)))
        )
        return """<script nonce="public">var ytInitialData = $data;</script>"""
    }

    private companion object {
        const val postId = "UgkxXPs1pCv4IffpPA9NY_pEiDgK6vsUZub1"
        const val otherId = "Ugkxvw3nKUJFYnzgAx5YBGKZ5wuaHdkelGlO"
    }
}
