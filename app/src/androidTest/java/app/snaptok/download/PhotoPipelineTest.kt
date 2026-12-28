package app.snaptok.download

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.test.platform.app.InstrumentationRegistry
import app.snaptok.core.FailurePolicy
import app.snaptok.data.DownloadJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID

class PhotoPipelineTest {
    @Test fun slideshowPreservesImagesAndLoopsSoundtrack() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val root = File(context.cacheDir, "photo-test-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val images = listOf(Color.RED, Color.GREEN, Color.BLUE).mapIndexed { index, colour ->
                val file = File(root, "photo-$index.jpg")
                val bitmap = Bitmap.createBitmap(if (index == 1) 300 else 480, if (index == 1) 480 else 300, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(colour); file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }; bitmap.recycle(); file
            }
            val originals = images.map { it.readBytes() }
            val audio = File(root, "sound.m4a")
            instrument.context.assets.open("audio-only.m4a").use { input -> audio.outputStream().use { input.copyTo(it) } }
            val output = File(root, "slideshow.mp4").apply { writeText("A previously interrupted render") }
            PhotoSlideshow.render(context, images, audio, output, 2, 720) {}
            MediaMetadataRetriever().use { media ->
                media.setDataSource(output.absolutePath)
                assertEquals("yes", media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes", media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                assertTrue(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 5700..6500)
                listOf(Color.RED, Color.GREEN, Color.BLUE).forEachIndexed { index, expected ->
                    val frame = requireNotNull(media.getFrameAtTime((index * 2 + 1) * 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        val actual = frame.getPixel(frame.width / 2, frame.height / 2)
                        assertTrue("Wrong image at ${index * 2 + 1} seconds", when (expected) {
                            Color.RED -> Color.red(actual) > 160 && Color.green(actual) < 90 && Color.blue(actual) < 90
                            Color.GREEN -> Color.green(actual) > 160 && Color.red(actual) < 90 && Color.blue(actual) < 90
                            else -> Color.blue(actual) > 160 && Color.red(actual) < 90 && Color.green(actual) < 90
                        })
                    } finally { frame.recycle() }
                }
            }
            PhotoSlideshow.verifySlideshow(output, 6_000_000L, withMusic = true)
            assertTrue(runCatching { PhotoSlideshow.verifySlideshow(output, 8_000_000L, withMusic = true) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { PhotoSlideshow.verifySlideshow(output, 6_000_000L, withMusic = false) }.exceptionOrNull() is IOException)
            assertTrue(root.listFiles().orEmpty().none { it.name.startsWith("slideshow-") })
            images.forEachIndexed { index, file -> assertArrayEquals(originals[index], file.readBytes()) }
        } finally { root.deleteRecursively() }
    }

    @Test fun imageCandidatesAreValidatedBeforeKeepingTheAlbumsOriginalOrder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "photo-candidates-${UUID.randomUUID()}").apply { mkdirs() }
        val first = png(Color.RED)
        val second = png(Color.BLUE)
        val truncated = "$CDN/truncated.png"
        val red = "$CDN/red.png"
        val blue = "$CDN/blue.png"
        val requests = mutableListOf<String>()
        val downloader = PhotoDownloader(context, publicHost) { url ->
            requests += url.toString()
            when (url.toString()) {
                PAGE -> Response(url, 200, meta(listOf(listOf(truncated, red), listOf(blue))))
                truncated -> Response(url, 200, first.copyOf(33))
                red -> Response(url, 200, first)
                blue -> Response(url, 200, second)
                else -> error("Unexpected fixture request $url")
            }
        }
        try {
            val result = requireNotNull(downloader.downloadIfPhoto(DownloadJob("album", POST, photoMode = "images"), root) {})
            val outputs = listOf(result) + result.extraOutputs
            assertEquals(listOf(PAGE, truncated, red, blue), requests)
            assertEquals(2, outputs.size)
            assertTrue(outputs.all { it.photo && it.mimeType == "image/png" })
            assertArrayEquals(first, outputs[0].file.readBytes())
            assertArrayEquals(second, outputs[1].file.readBytes())
            assertTrue(root.listFiles().orEmpty().none { it.extension == "image" })
        } finally { root.deleteRecursively() }
    }

    @Test fun tiktokVideoAliasHonoursAllThreePhotoModesAndUsesPlayableSoundtrack() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val root = File(context.cacheDir, "photo-modes-${UUID.randomUUID()}").apply { mkdirs() }
        val red = png(Color.RED, size = 320)
        val blue = png(Color.BLUE, size = 320)
        val sound = instrument.context.assets.open("audio-only.m4a").use { it.readBytes() }
        val page = meta(listOf(listOf("$CDN/red.png"), listOf("$CDN/blue.png")))
        val items = """[{"urlList":["$CDN/red.png"]},{"urlList":["$CDN/blue.png"]}]"""
        val embed = """<script id="__FRONTITY_CONNECT_STATE__">{"source":{"data":{"/embed/v2/1234567890":{"videoData":{
            "itemInfos":{"id":"1234567890"},"imagePostInfo":{"displayImages":$items},
            "musicInfos":{"playUrl":["$CDN/unplayable","$CDN/music"]}}}}}}</script>""".toByteArray()
        try {
            for (mode in listOf("images", "slideshow", "both")) {
                val requests = mutableListOf<String>()
                val downloader = PhotoDownloader(context, publicHost) { url ->
                    requests += url.toString()
                    val body = when (url.toString()) {
                        PAGE -> page
                        EMBED -> embed
                        "$CDN/red.png" -> red
                        "$CDN/blue.png" -> blue
                        "$CDN/unplayable" -> "Not audio".toByteArray()
                        "$CDN/music" -> sound
                        else -> error("Unexpected fixture request $url")
                    }
                    Response(url, 200, body)
                }
                val job = DownloadJob("album", PAGE, photoMode = mode, slideSeconds = 2)
                val directory = File(root, mode)
                assertNull(downloader.downloadIfPhoto(job, directory) {})
                assertNull(downloader.downloadTikTokVideoAlias(job, directory, "9876543210") {})
                assertTrue(requests.isEmpty())
                val result = requireNotNull(downloader.downloadTikTokVideoAlias(job, directory, "1234567890") {})
                val outputs = listOf(result) + result.extraOutputs
                val originals = outputs.filter { it.photo }
                val slideshow = outputs.filter { !it.photo }
                if (mode == "slideshow") assertTrue(originals.isEmpty()) else {
                    assertEquals(2, originals.size)
                    assertArrayEquals(red, originals[0].file.readBytes())
                    assertArrayEquals(blue, originals[1].file.readBytes())
                }
                val expected = mutableListOf(PAGE)
                if (mode != "images") expected += EMBED
                expected += listOf("$CDN/red.png", "$CDN/blue.png")
                if (mode == "images") assertTrue(slideshow.isEmpty()) else {
                    PhotoSlideshow.verifySlideshow(slideshow.single().file, 4_000_000L, withMusic = true)
                    expected += listOf("$CDN/unplayable", "$CDN/music")
                }
                assertEquals(expected, requests)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun albumAndSoundtrackRequestsKeepTemporaryAndBlockedFailuresDistinct() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "photo-retry-${UUID.randomUUID()}").apply { mkdirs() }
        val job = DownloadJob("album", POST, photoMode = "both")
        val image = "$CDN/image.png"
        val music = "$CDN/music.m4a"
        val requests = mutableListOf<String>()
        try {
            for (status in listOf(403, 408, 429, 500, 502, 503, 504)) {
                requests.clear()
                val downloader = PhotoDownloader(context, publicHost) { url -> requests += url.toString(); Response(url, status) }
                val error = requireNotNull(runCatching { downloader.downloadIfPhoto(job, root) {} }.exceptionOrNull())
                assertEquals(listOf(PAGE), requests)
                assertEquals(status, (error as PhotoHttpException).status)
                assertEquals(status != 403 && status != 429, FailurePolicy.shouldRetry(FailurePolicy.classify(error), 0))
            }
            val short = "https://vt.tiktok.com/Fixture1/"
            val shortened = job.copy(url = short)
            for (status in listOf(403, 429)) {
                requests.clear()
                val downloader = PhotoDownloader(context, publicHost) { url ->
                    requests += url.toString()
                    when (url.toString()) {
                        short -> Response(url, 302, location = "$POST?tracking=1")
                        PAGE -> Response(url, status)
                        else -> error("Unexpected fixture request $url")
                    }
                }
                val error = requireNotNull(runCatching { downloader.downloadIfPhoto(shortened, root) {} }.exceptionOrNull())
                assertEquals(listOf(short, PAGE), requests)
                assertEquals(status, (error as PhotoHttpException).status)
            }
            for (location in listOf(PAGE, POST.replace("www.tiktok.com", "www.tiktok.com.evil.test"),
                POST.replace("www.tiktok.com", "www.tiktok.com:443"), POST.replace("https://", "https://fixture@"))) {
                requests.clear()
                val downloader = PhotoDownloader(context, publicHost) { url ->
                    requests += url.toString()
                    check(url.toString() == short)
                    Response(url, 302, location = location)
                }
                assertNull(downloader.downloadIfPhoto(shortened, root) {})
                assertEquals(listOf(short), requests)
            }
            val photo = png(Color.GREEN)
            for (status in listOf(404, 503, null)) {
                requests.clear()
                val downloader = PhotoDownloader(context, publicHost) { url ->
                    requests += url.toString()
                    when (url.toString()) {
                        PAGE -> Response(url, 200, meta(listOf(listOf(image)), music))
                        image -> Response(url, 200, photo)
                        music -> if (status == null) throw SocketTimeoutException("Read timed out") else Response(url, status)
                        else -> error("Unexpected fixture request $url")
                    }
                }
                val error = requireNotNull(runCatching { downloader.downloadIfPhoto(job, root) {} }.exceptionOrNull())
                assertEquals(listOf(PAGE, image, music), requests)
                assertEquals(status != 404, FailurePolicy.shouldRetry(FailurePolicy.classify(error), 0))
                if (status == 404) assertTrue(error is PhotoPostException && error.message.orEmpty().contains("music could not be downloaded"))
                if (status == 503) assertEquals(503, (error as PhotoHttpException).status)
                if (status == null) assertTrue(error is SocketTimeoutException)
                assertFalse(File(root, "slideshow.mp4").exists())
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun suppliedLivePhotoPost() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("photoUrl") ?: return@runBlocking
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "photo-live-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val result = PhotoDownloader(context).downloadIfPhoto(DownloadJob(UUID.randomUUID().toString(), url, photoMode = "both", qualityHeight = 480), root) {}!!
            val outputs = listOf(result) + result.extraOutputs
            assertEquals(10, outputs.count { it.photo })
            assertEquals(1, outputs.count { !it.photo })
            MediaMetadataRetriever().use { media -> media.setDataSource(outputs.first { !it.photo }.file.absolutePath)
                assertEquals("yes", media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                assertTrue(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 29700..30700)
            }
        } finally { root.deleteRecursively() }
    }

    private fun png(colour: Int, size: Int = 32): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(colour)
            ByteArrayOutputStream().apply { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun meta(images: List<List<String>>, music: String? = null): ByteArray {
        val items = images.joinToString(",") { candidates ->
            """{"imageURL":{"urlList":[${candidates.joinToString(",") { "\"$it\"" }}]}}"""
        }
        val sound = if (music == null) "{}" else """{"playUrl":"$music"}"""
        return """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">{"__DEFAULT_SCOPE__":{"webapp.video-detail":{"itemInfo":{"itemStruct":{"id":"1234567890","imagePost":{"images":[$items]},"music":$sound}}}}}</script>""".toByteArray()
    }

    private class Response(url: URL, private val status: Int, private val body: ByteArray = byteArrayOf(),
                           private val location: String? = null) : HttpURLConnection(url) {
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name.equals("Location", ignoreCase = true)) location else null
        override fun getContentLengthLong() = body.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(body)
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }

    private companion object {
        /** Fixture hosts are never contacted, so their names must not need a real DNS server either. */
        val publicHost = { _: String -> arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        const val POST = "https://www.tiktok.com/@fixture/photo/1234567890"
        const val PAGE = "https://www.tiktok.com/@fixture/video/1234567890"
        const val EMBED = "https://www.tiktok.com/embed/v2/1234567890"
        const val CDN = "https://a.tiktokcdn.com"
    }
}
