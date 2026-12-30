package app.snaptok.download

import android.app.Application
import app.snaptok.core.VideoLink
import app.snaptok.data.DownloadJob
import app.snaptok.security.PublicNetworkBlockedException
import app.snaptok.data.DownloadOptions
import app.snaptok.data.downloadRequestKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhotoMetadataTest {
    private fun html(images: JSONArray = JSONArray().put(image("first")).put(image("second"))): String {
        val item = JSONObject().put("id", "123456789").put("desc", "Photo post")
            .put("imagePost", JSONObject().put("images", images)).put("music", JSONObject().put("playUrl", "https://sf16.tiktokcdn.com/sound.mp3"))
        return "<script id=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\">${JSONObject().put("__DEFAULT_SCOPE__", JSONObject().put("webapp.video-detail", JSONObject().put("itemInfo", JSONObject().put("itemStruct", item))))}</script>"
    }
    private fun image(name: String) = JSONObject().put("imageURL", JSONObject().put("urlList", JSONArray().put("https://p16.tiktokcdn.com/$name.jpg")))
    @Test fun preservesImageOrderAndMusic() {
        val post = PhotoMetadata.parse(html(), "123456789")
        assertEquals("https://p16.tiktokcdn.com/first.jpg", post.images[0][0])
        assertEquals("https://p16.tiktokcdn.com/second.jpg", post.images[1][0])
        assertEquals(listOf("https://sf16.tiktokcdn.com/sound.mp3"), post.soundtrackUrls)
    }
    @Test fun photoLinkIsAcceptedWithoutTracking() {
        assertEquals("https://www.tiktok.com/@creator/photo/123456789", VideoLink.parse("https://www.tiktok.com/@creator/photo/123456789?tracking=yes").url)
    }
    @Test fun slideshowOptionsHaveIndependentRequestIdentity() {
        val images = DownloadOptions()
        assertNotEquals(downloadRequestKey("link", images), downloadRequestKey("link", images.copy(photoMode = "slideshow")))
        assertNotEquals(downloadRequestKey("link", images.copy(photoMode = "both")), downloadRequestKey("link", images.copy(photoMode = "both", slideMusic = false)))
    }
    @Test fun rejectsWrongPostAndMissingImages() {
        assertThrows(PhotoPostException::class.java) { PhotoMetadata.parse(html(), "999999999") }
        assertThrows(PhotoPostException::class.java) { PhotoMetadata.parse(html(JSONArray()), "123456789") }
    }

    @Test fun cutOffPageIsRetryableWithoutAnEmbedOrMediaRequest() {
        val requested = mutableListOf<String>()
        val context = RuntimeEnvironment.getApplication()
        val downloader = PhotoDownloader(context, publicHost) { url ->
            requested += url.toString()
            // Even a parseable body is incomplete when the provider advertised additional bytes.
            response(url, html(), missing = 20)
        }
        val error = assertThrows(IOException::class.java) {
            runBlocking { downloader.downloadIfPhoto(DownloadJob("photos", POST), context.cacheDir) {} }
        }
        assertEquals(listOf(POST), requested)
        assertTrue(app.snaptok.core.FailurePolicy.classify(error).retryable)
    }

    @Test fun shorterEmbedCannotReplaceAPartiallyAccessibleAlbum() {
        val requested = mutableListOf<String>()
        val context = RuntimeEnvironment.getApplication()
        val partial = html(JSONArray().put(image("first")).put(JSONObject()))
        val embed = """<script id="__FRONTITY_CONNECT_STATE__">{"source":{"data":{"/embed/v2/123456789":{"videoData":{
            "itemInfos":{"id":"123456789"},"imagePostInfo":{"displayImages":[{"urlList":["https://p16.tiktokcdn.com/first.jpg"]}]}
            }}}}}</script>"""
        val downloader = PhotoDownloader(context, publicHost) { url ->
            requested += url.toString()
            response(url, if (url.toString() == EMBED) embed else partial)
        }
        val error = assertThrows(PhotoPostException::class.java) {
            runBlocking { downloader.downloadIfPhoto(DownloadJob("photos", POST), context.cacheDir) {} }
        }
        assertTrue(error.message.orEmpty().contains("Image 2"))
        assertEquals(listOf(POST, PAGE, EMBED), requested)
    }

    @Test fun providerRestrictionStopsBeforeEmbedOrMediaRequests() {
        val context = RuntimeEnvironment.getApplication()
        for (body in listOf(html().replace("\"itemInfo\":", "\"statusCode\":10216,\"itemInfo\":"),
            html().replace("\"desc\":", "\"privateItem\":true,\"desc\":"))) {
            val requested = mutableListOf<String>()
            val downloader = PhotoDownloader(context, publicHost) { url -> requested += url.toString(); response(url, body) }
            val error = assertThrows(PhotoPostException::class.java) {
                runBlocking { downloader.downloadIfPhoto(DownloadJob("photos", POST), context.cacheDir) {} }
            }
            assertFalse(app.snaptok.core.FailurePolicy.classify(error).retryable)
            assertEquals(listOf(POST), requested)
        }
    }

    @Test fun everyHopMustResolveToAPublicAddress() {
        val context = RuntimeEnvironment.getApplication()
        val local = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val album = html(JSONArray().put(image("first")))
        // The page itself, a photo, and the target of a redirect.
        for ((blocked, allowed) in listOf("www.tiktok.com" to emptyList<String>(), "p16.tiktokcdn.com" to listOf(POST), "m.tiktok.com" to listOf(POST))) {
            val requested = mutableListOf<String>()
            val downloader = PhotoDownloader(context, { host -> if (host == blocked) arrayOf(local) else publicHost(host) }) { url ->
                requested += url.toString()
                if (blocked == "m.tiktok.com") object : HttpURLConnection(url) {
                    override fun getResponseCode() = 302
                    override fun getHeaderField(name: String?) = "https://m.tiktok.com/@creator/video/123456789"
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                } else response(url, album)
            }
            val folder = java.io.File(context.cacheDir, "guard").apply { mkdirs() }
            assertThrows(blocked, PublicNetworkBlockedException::class.java) {
                runBlocking { downloader.downloadIfPhoto(DownloadJob("photos", POST), folder) {} }
            }
            assertEquals("Nothing was requested from $blocked", allowed, requested)
        }
    }

    private fun response(url: URL, html: String, missing: Int = 0): HttpURLConnection = object : HttpURLConnection(url) {
        private val bytes = html.toByteArray()
        override fun getResponseCode() = 200
        override fun getContentLengthLong() = bytes.size.toLong() + missing
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }
    @Test fun rejectsUntrustedMediaHosts() {
        listOf("http://p16.tiktokcdn.com/a.jpg", "https://tiktokcdn.com.evil.test/a.jpg", "https://127.0.0.1/a.jpg", "https://user@p16.tiktokcdn.com/a.jpg").forEach { assertFalse(PhotoMetadata.mediaURL(it)) }
    }
    @Test fun embedFallbackPreservesIdentityAndImageOrder() {
        val video = JSONObject().put("itemInfos", JSONObject().put("id", "123456789").put("text", "Photo post"))
            .put("imagePostInfo", JSONObject().put("displayImages", JSONArray().put(JSONObject().put("urlList", JSONArray().put("https://p16.tiktokcdn.com/first.jpg")))) )
            .put("musicInfos", JSONObject().put("playUrl", JSONArray().put("https://evil.test/sound.mp3")
                .put("https://sf16.tiktokcdn.com/sound.mp3").put("https://sf16.tiktokcdn.com/backup.mp3")))
        val root = JSONObject().put("source", JSONObject().put("data", JSONObject().put("/embed/v2/123456789", JSONObject().put("videoData", video))))
        val result = PhotoMetadata.parseEmbed("<script id=\"__FRONTITY_CONNECT_STATE__\">$root</script>", "123456789")
        assertEquals("https://p16.tiktokcdn.com/first.jpg", result.images.single().single())
        assertEquals(listOf("https://sf16.tiktokcdn.com/sound.mp3", "https://sf16.tiktokcdn.com/backup.mp3"), result.soundtrackUrls)
    }

    private companion object {
        val publicHost = { _: String -> arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        const val POST = "https://www.tiktok.com/@creator/photo/123456789"
        const val PAGE = "https://www.tiktok.com/@creator/video/123456789"
        const val EMBED = "https://www.tiktok.com/embed/v2/123456789"
    }
}
