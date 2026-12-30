package app.snaptok.download

import android.app.Application
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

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

    @Test fun followsOnlyThePostsOwnCanonicalPages() = runBlocking {
        val album = page(thread(post(image("https://yt3.ggpht.com/one=s1080" to 1080))))
        val community = "https://www.youtube.com/channel/UCabcdefghijklmnopqrstuv/community?lb=$postId"
        // A single-quoted initial data assignment is the same public data.
        val quoted = album.replace("var ytInitialData = ", "window['ytInitialData'] = ")
        for ((location, body) in listOf("/post/$postId" to album, community to quoted)) {
            val requests = mutableListOf<String>()
            val post = YouTubePhotoPost.load(POST, publicHost) { url ->
                requests += url.toString()
                if (url.toString() == POST && requests.size == 1) response(url, 301, location = location) else response(url, 200, body = body)
            }
            assertEquals(1, post?.images?.size)
            assertEquals(listOf(POST, URI(POST).resolve(location).toString()), requests)
        }
    }

    @Test fun consentSignInRemovalAndOtherPagesFailClearlyWithoutFollowingThem() = runBlocking {
        val cases = listOf(
            response(301, "https://consent.youtube.com/m?continue=https%3A%2F%2Fwww.youtube.com%2Fpost%2F$postId") to YouTubePhotoPost.CONSENT,
            response(302, "https://accounts.google.com/ServiceLogin?service=youtube") to YouTubePhotoPost.SIGN_IN,
            response(302, "https://www.youtube.com/post/$otherId") to YouTubePhotoPost.ELSEWHERE,
            response(302, "https://www.youtube.com/@creator") to YouTubePhotoPost.ELSEWHERE,
            response(302, "https://www.youtube.com.evil.invalid/post/$postId") to YouTubePhotoPost.ELSEWHERE,
            response(302, "http://www.youtube.com/post/$postId") to YouTubePhotoPost.ELSEWHERE,
            response(404) to YouTubePhotoPost.REMOVED,
            response(401) to YouTubePhotoPost.SIGN_IN,
            response(200, body = """<html><form action="https://consent.youtube.com/save" method="POST"></form></html>""") to YouTubePhotoPost.CONSENT,
        )
        for ((reply, message) in cases) {
            val requests = mutableListOf<String>()
            val error = runCatching { YouTubePhotoPost.load(POST, publicHost) { url -> requests += url.toString(); reply(url) } }.exceptionOrNull()
            assertEquals(message, (error as? PhotoPostException)?.message)
            assertEquals(listOf(POST), requests)
        }
        val blocked = runCatching { YouTubePhotoPost.load(POST, publicHost) { response(it, 429) } }.exceptionOrNull()
        assertEquals(429, (blocked as PhotoHttpException).status)
        assertNull(YouTubePhotoPost.load("https://www.youtube.com/post/$postId?share=1", publicHost) { error("Not requested") })
    }

    private fun response(status: Int, location: String? = null, body: String = ""): (URL) -> HttpURLConnection =
        { url -> response(url, status, location, body) }

    private fun response(url: URL, status: Int, location: String? = null, body: String = ""): HttpURLConnection = object : HttpURLConnection(url) {
        private val bytes = body.toByteArray()
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name.equals("Location", ignoreCase = true)) location else null
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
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
        const val POST = "https://www.youtube.com/post/$postId"
        val publicHost = { _: String -> arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
    }
}
