package app.snaptok.download

import android.app.Application
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.ui.DownloadRecoveryAction
import app.snaptok.ui.downloadRecovery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Offline copies of TikTok's public layouts. No request leaves the test, and no music is fetched or made. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TikTokPhotoLayoutTest {
    @Test fun theCanonicalPhotoPageIsReadBeforeTheVideoAliasOrEmbed() {
        val requests = requestsFor(mapOf(POST to universal(withMusic = true))) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "images"), folder()) {}
        }
        // The first image is refused, so the album stops there. Only its order matters here.
        assertEquals(listOf(POST, slide(1)), requests)
    }

    @Test fun aPhotoPageWithoutPostDataFallsBackToTheVideoAliasThenTheEmbed() {
        val shell = "<!DOCTYPE html><html><head><title>TikTok - Make Your Day</title></head><body><div id=\"app\"></div></body></html>"
        val viaAlias = requestsFor(mapOf(POST to shell, PAGE to universal(withMusic = true))) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "images"), folder()) {}
        }
        assertEquals(listOf(POST, PAGE, slide(1)), viaAlias)

        // A removed layout answers 404. The embed, the last public layout, still names the same post.
        val viaEmbed = requestsFor(mapOf(POST to shell, PAGE to null, EMBED to embed())) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "images"), folder()) {}
        }
        assertEquals(listOf(POST, PAGE, EMBED, slide(1)), viaEmbed)
    }

    @Test fun theEarlierSigiLayoutIsReadWithTheSameIdentityAndOrder() {
        val post = PhotoMetadata.parse(sigi(), ID)
        // The full image and its mirror first, then the display copy of the same slide.
        assertEquals((1..3).map { listOf(slide(it), mirror(it), display(it)) }, post.images)
        assertEquals("public.creator", post.creator)
        assertEquals("Three slides from the coast", post.caption)
        assertEquals(listOf(MUSIC), post.soundtrackUrls)

        // The module key and the item must both be the requested post.
        assertThrows(PhotoPostException::class.java) { PhotoMetadata.parse(sigi(), OTHER) }
        assertThrows(PhotoPostException::class.java) { PhotoMetadata.parse(sigi(itemId = OTHER), ID) }
        // A current page that lacks the item falls back to the earlier state on the same page.
        val both = universal(withMusic = true).replace("\"itemInfo\":", "\"unrelated\":") + sigi()
        assertEquals(3, PhotoMetadata.parse(both, ID).images.size)
        val malformed = """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">{</script>""" + sigi()
        assertEquals(3, PhotoMetadata.parse(malformed, ID).images.size)
    }

    @Test fun modernEmbedRoutesStillRequireTheExactPostAndCompleteAlbum() {
        val body = universal(false).substringAfter("application/json\">").substringBefore("</script>")
        val detail = org.json.JSONObject(body).getJSONObject("__DEFAULT_SCOPE__").getJSONObject("webapp.video-detail")
        for (layout in listOf("SSR", "ROUTER")) {
            val html = """<script id="__MODERN_""" + layout + """_DATA__">{"loaderData":{"embed":$detail}}</script>"""
            assertEquals(3, PhotoMetadata.parseEmbed(html, ID).images.size)
            assertThrows(PhotoPostException::class.java) { PhotoMetadata.parseEmbed(html, OTHER) }
            assertThrows(PhotoPostException::class.java) { PhotoMetadata.parseEmbed(html.replace("\"statusCode\":0", "\"statusCode\":1"), ID) }
        }
    }

    @Test fun aDisplayCopyCanServeASlideButNeverReplaceAMissingOne() {
        val displayOnly = universal(withMusic = false).replace("\"imageURL\":{\"urlList\":[\"${slide(2)}\",\"${mirror(2)}\"]},", "")
        assertEquals(listOf(display(2)), PhotoMetadata.parse(displayOnly, ID).images[1])

        val watermarkOnly = displayOnly.replace("\"displayImage\":{\"urlList\":[\"${display(2)}\"]},", "")
        val error = assertThrows(PhotoPostException::class.java) { PhotoMetadata.parse(watermarkOnly, ID) }
        assertTrue(error.message.orEmpty().contains("Image 2"))
    }

    @Test fun requestedMusicIsTakenFromTheNextLayoutThatHasTheSameAlbum() {
        val withoutMusic = universal(withMusic = false)
        val fromAlias = requestsFor(mapOf(POST to withoutMusic, PAGE to universal(withMusic = true))) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "both", slideMusic = true), folder()) {}
        }
        assertEquals("The alias had music, so the embed was not needed", listOf(POST, PAGE, slide(1)), fromAlias)

        val fromEmbed = requestsFor(mapOf(POST to withoutMusic, PAGE to withoutMusic, EMBED to embed(withMusic = true))) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "both", slideMusic = true), folder()) {}
        }
        assertEquals(listOf(POST, PAGE, EMBED, slide(1)), fromEmbed)
        val alternate = requestsFor(mapOf(POST to null, PAGE to withoutMusic, EMBED to embed(withMusic = true))) { downloader ->
            downloader.downloadIfPhoto(DownloadJob("photos", POST, photoMode = "both", slideMusic = true), folder()) {}
        }
        assertEquals(listOf(POST, PAGE, EMBED, slide(1)), alternate)
    }

    @Test fun missingMusicFailsBeforeAnyMediaAndOffersAnExplicitSilentRetry() {
        val requests = mutableListOf<String>()
        val job = DownloadJob("photos", POST, photoMode = "slideshow", slideMusic = true)
        val error = assertThrows(PhotoSoundtrackException::class.java) {
            runBlocking {
                downloader(mapOf(POST to universal(false), PAGE to universal(false), EMBED to embed(withMusic = false)), requests)
                    .downloadIfPhoto(job, folder()) {}
            }
        }
        assertEquals(listOf(POST, PAGE, EMBED), requests)
        assertTrue(error.message.orEmpty().startsWith("TikTok did not make this post's music publicly available"))
        val failure = FailurePolicy.classify(error)
        assertFalse(failure.retryable)
        val recovery = downloadRecovery(job.copy(status = JobStatus.FAILED, error = failure.message), false)
        assertEquals(DownloadRecoveryAction.WITHOUT_MUSIC, recovery.action)
    }

    private fun requestsFor(pages: Map<String, String?>, block: suspend (PhotoDownloader) -> Unit): List<String> {
        val requests = mutableListOf<String>()
        val error = runCatching { runBlocking { block(downloader(pages, requests)) } }.exceptionOrNull()
        assertTrue("Expected the refused first slide, saw $error", error is PhotoHttpException && error.status == 403)
        return requests
    }

    /** Unlisted addresses are refused like a blocked CDN request. A null page is a removed layout. */
    private fun downloader(pages: Map<String, String?>, requests: MutableList<String>) =
        PhotoDownloader(RuntimeEnvironment.getApplication(), { arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }) { url ->
            requests += url.toString()
            val known = url.toString() in pages
            val body = pages[url.toString()]
            response(url, if (!known) 403 else if (body == null) 404 else 200, body.orEmpty())
        }

    private fun response(url: URL, status: Int, body: String): HttpURLConnection = object : HttpURLConnection(url) {
        private val bytes = body.toByteArray()
        override fun getResponseCode() = status
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }

    private fun folder() = java.io.File(RuntimeEnvironment.getApplication().cacheDir, "tiktok-layouts").apply { mkdirs() }

    private companion object {
        const val ID = "7451234567890123456"
        const val OTHER = "7451234567890000000"
        const val POST = "https://www.tiktok.com/@public.creator/photo/$ID"
        const val PAGE = "https://www.tiktok.com/@public.creator/video/$ID"
        const val EMBED = "https://www.tiktok.com/embed/v2/$ID"
        const val MUSIC = "https://sf16-ies-music-va.tiktokcdn.com/obj/tos-useast2a-ve-2774/original.mp3"

        fun slide(n: Int) = "https://p16-sign-va.tiktokcdn.com/tos-maliva-i-photomode-us/slide$n~tplv-photomode-image.jpeg?x-expires=1735689600&x-signature=s$n"
        fun mirror(n: Int) = "https://p19-sign-va.tiktokcdn.com/tos-maliva-i-photomode-us/slide$n~tplv-photomode-image.jpeg?x-expires=1735689600&x-signature=m$n"
        fun display(n: Int) = "https://p16-sign-va.tiktokcdn.com/tos-maliva-i-photomode-us/slide$n~tplv-photomode-2k-shrink.jpeg?x-signature=d$n"

        fun images() = (1..3).joinToString(",") { n ->
            """{"imageURL":{"urlList":["${slide(n)}","${mirror(n)}"]},"displayImage":{"urlList":["${display(n)}"]},""" +
                """"ownerWatermarkImage":{"urlList":["https://p16-sign-va.tiktokcdn.com/watermark$n.jpeg"]},"imageWidth":1080,"imageHeight":1920}"""
        }

        fun music(withMusic: Boolean) = if (withMusic) """{"id":"7450000000000000001","title":"original sound","playUrl":"$MUSIC"}"""
            else """{"id":"7450000000000000001","title":"original sound","playUrl":""}"""

        fun universal(withMusic: Boolean) = """<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>Three slides | TikTok</title>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">{"__DEFAULT_SCOPE__":{"webapp.app-context":{"language":"en","region":"AU"},
            "webapp.video-detail":{"itemInfo":{"itemStruct":{"id":"$ID","desc":"Three slides from the coast","createTime":"1735000000",
            "author":{"id":"6800000000000000000","uniqueId":"public.creator","nickname":"Public Creator"},"music":${music(withMusic)},
            "imagePost":{"images":[${images()}],"title":""},"stats":{"playCount":1}}},"statusCode":0,"statusMsg":""}}}</script>
            <script>window.__tea_cache = {};</script></head><body><div id="app"></div></body></html>"""

        fun sigi(itemId: String = ID) = """<script id="SIGI_STATE" type="application/json">{"AppContext":{"appContext":{"language":"en"}},
            "ItemModule":{"$ID":{"id":"$itemId","desc":"Three slides from the coast","author":"public.creator",
            "music":${music(true)},"imagePost":{"images":[${images()}]}}},"ItemList":{"video":{"list":["$ID"]}}}</script>"""

        fun embed(withMusic: Boolean = true): String {
            val slides = (1..3).joinToString(",") { """{"urlList":["${slide(it)}"]}""" }
            val sound = if (withMusic) """"musicInfos":{"playUrl":["$MUSIC"]},""" else ""
            return """<html><body><script id="__FRONTITY_CONNECT_STATE__" type="application/json">{"source":{"data":{"/embed/v2/$ID":{"videoData":{
                "itemInfos":{"id":"$ID","text":"Three slides from the coast"},"authorInfos":{"uniqueId":"public.creator"},$sound
                "imagePostInfo":{"displayImages":[$slides]}}}}}}</script></body></html>"""
        }
    }
}
