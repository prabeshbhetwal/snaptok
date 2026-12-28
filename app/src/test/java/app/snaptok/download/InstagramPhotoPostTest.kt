package app.snaptok.download

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InstagramPhotoPostTest {
    @Test fun verifiedRichEmbedsRetainAllImagesInOrder() = runBlocking {
        val requests = mutableListOf<String>()
        val post = requireNotNull(InstagramPhotoPost.load(POST) { url -> requests += url; fixture() })
        assertEquals(listOf("${POST}embed/", "${POST}embed/captioned/"), requests)
        assertEquals(MEDIA, post.id)
        assertEquals("Fixture creator", post.creator)
        assertEquals(listOf(FIRST, SECOND), post.images.map { it.single() })
        assertTrue(post.soundtrackUrls.isEmpty())
        assertEquals("The download engine gives the same items these ids", listOf("Instagram:HW80N", "Instagram:HW80O"), post.itemIds)
    }

    @Test fun completeExplicitCountDoesNotNeedASecondRequest() = runBlocking {
        val requests = mutableListOf<String>()
        assertNotNull(InstagramPhotoPost.load(POST) { url -> requests += url; fixture(count = 2) })
        assertEquals(listOf("${POST}embed/"), requests)
    }

    @Test fun incompleteOrConflictingSlidesNeverBecomeAnAlbum() = runBlocking {
        for (html in listOf(fixture(count = 3), fixture(paged = true), fixture(code = "WrongCode"),
            fixture(video = true), fixture(duplicate = true), fixture(invalidCdn = true),
            fixture().replace("all_carousel_children\":false", "all_carousel_children\":true"))) {
            val requests = mutableListOf<String>()
            assertNull(InstagramPhotoPost.load(POST) { url -> requests += url; html })
            assertEquals(listOf("${POST}embed/"), requests)
        }
        assertNull(InstagramPhotoPost.load(POST) { url -> fixture(reversed = url.endsWith("captioned/")) })
        val coverOnly = """<meta property="og:image" content="$FIRST">"""
        assertNull(InstagramPhotoPost.load(POST) { coverOnly })
    }

    @Test fun embedConfirmsTheNumberOfItemsOfAPostWithVideos() = runBlocking {
        val requests = mutableListOf<String>()
        assertEquals(2, InstagramPhotoPost.countItems(POST) { url -> requests += url; fixture(count = 2, video = true) })
        assertEquals(listOf("${POST}embed/"), requests)
        requests.clear()
        assertEquals(2, InstagramPhotoPost.countItems(POST) { url -> requests += url; fixture(video = true) })
        assertEquals("Without a count, two pages must agree", listOf("${POST}embed/", "${POST}embed/captioned/"), requests)

        for (html in listOf(fixture(count = 3), fixture(paged = true), fixture(code = "WrongCode"), fixture(duplicate = true), "")) {
            assertNull(InstagramPhotoPost.countItems(POST) { html })
        }
        assertNull(InstagramPhotoPost.countItems(POST) { url -> fixture(video = true, reversed = url.endsWith("captioned/")) })
        assertNull(InstagramPhotoPost.countItems(POST) { url -> if (url.endsWith("captioned/")) null else fixture(video = true) })
    }

    @Test fun mediaHostScopeIsLimitedToInstagramContent() {
        assertTrue(isInstagramPhotoMedia(FIRST))
        assertTrue(isInstagramPhotoMedia(SECOND))
        listOf("https://instagram.example.fbcdn.net.evil.test/v/image.jpg", "https://scontent.fbcdn.net/v/image.jpg",
            "http://scontent.cdninstagram.com/v/image.jpg", "https://user@instagram.fsyd11-2.fna.fbcdn.net/v/image.jpg",
            "https://instagram.fsyd11-2.fna.fbcdn.net:443/v/image.jpg", "https://a.tiktokcdn.com/v/image.jpg").forEach {
            assertFalse(it, isInstagramPhotoMedia(it))
        }
        assertFalse(InstagramPhotoPost.isSource("https://www.instagram.com/accounts/login/"))
        assertFalse(InstagramPhotoPost.isSource("https://www.instagram.com.evil.test/p/Fake/"))
    }

    @Test fun supportsReorderedPropsAndSinglePhotoGraphImageEmbeds() = runBlocking {
        val reordered = fixture(count = 2).replace("\"isRichEmbed\":true,\"isSidecar\":true", "\"isSidecar\":true,\"other\":1,\"isRichEmbed\":true")
        val sidecar = requireNotNull(InstagramPhotoPost.load(POST) { reordered })
        assertEquals(2, sidecar.images.size)

        val singleNode = JSONObject().put("__typename", "GraphImage").put("id", MEDIA).put("shortcode", "Sample123")
            .put("is_video", false).put("display_url", FIRST)
            .put("dimensions", JSONObject().put("width", 1080).put("height", 1080))
            .put("owner", JSONObject().put("username", "SingleCreator"))
        val singleJson = JSONObject()
            .put("context", JSONObject().put("type", "GraphImage").put("shortcode", "Sample123").put("copyright_blocked", false))
            .put("gql_data", JSONObject().put("shortcode_media", singleNode))
        val singleHtml = """<body data-media-id="$MEDIA"><script type="application/json">{"props":{"isRichEmbed":true,"contextJSON":${JSONObject.quote(singleJson.toString())}}}</script></body>"""
        val single = requireNotNull(InstagramPhotoPost.load(POST) { singleHtml })
        assertEquals(listOf(listOf(FIRST)), single.images)
        assertEquals("SingleCreator", single.creator)
    }

    private fun fixture(
        code: String = "Sample123", count: Int? = null, paged: Boolean = false, video: Boolean = false,
        duplicate: Boolean = false, invalidCdn: Boolean = false, reversed: Boolean = false
    ): String {
        fun child(id: String, url: String, isVideo: Boolean) = JSONObject().put("node", JSONObject()
            .put("id", id).put("display_url", url).put("is_video", isVideo)
            .put("dimensions", JSONObject().put("width", 1080).put("height", 1080)))
        val first = child("123456781", FIRST, false)
        val second = child(if (duplicate) "123456781" else "123456782", if (invalidCdn) "https://evil.test/v/image.jpg" else SECOND, video)
        val children = JSONObject().put("edges", JSONArray(if (reversed) listOf(second, first) else listOf(first, second)))
        if (count != null) children.put("count", count)
        if (paged) children.put("page_info", JSONObject().put("has_next_page", true))
        val post = JSONObject().put("__typename", "GraphSidecar").put("id", MEDIA).put("shortcode", code).put("is_video", false)
            .put("owner", JSONObject().put("username", "Fixture creator")).put("edge_sidecar_to_children", children)
        val context = JSONObject().put("type", "GraphSidecar").put("shortcode", code).put("copyright_blocked", false)
        val json = JSONObject().put("context", context).put("gql_data", JSONObject().put("shortcode_media", post))
        return """<body data-media-id="$MEDIA"><script type="application/json">
            {"require":[["PolarisEmbedSidecarEntrypoint.react"]],"avoid_render_all_carousel_children":false,
            "props":{"isRichEmbed":true,"isSidecar":true,"contextJSON":${JSONObject.quote(json.toString())}}}
            </script></body>""".trimIndent()
    }

    private companion object {
        const val MEDIA = "1234567890"
        const val POST = "https://www.instagram.com/p/Sample123/"
        const val FIRST = "https://instagram.fsyd11-2.fna.fbcdn.net/v/image-1.jpg?fixture=one"
        const val SECOND = "https://scontent-a.cdninstagram.com/v/image-2.jpg?fixture=two"
    }
}
