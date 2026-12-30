package app.snaptok.update

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviewUpdateFeedTest {
    @get:Rule val folder = TemporaryFolder()

    private val feedUrl = "https://raw.githubusercontent.com/prabeshbhetwal/snaptok/master/updates/preview.json"
    private val apkUrl = "https://github.com/prabeshbhetwal/snaptok/releases/download/v0.6.4-preview/SnapTok-universal.apk"
    private val cdnUrl = "https://release-assets.githubusercontent.com/github-production-release-asset/1399107380/47df4c78-00f1-49ef-9d6e-4a6b03d813ff?signature=example"
    private val apk = byteArrayOf(1, 2, 3, 4)
    private val hash = "9f64a747e1b97f131fabb6b447296c9b6f0201e79fb3c5356e6c77e89b6a806a"

    @Test fun missingFeedCannotConfirmThatTheAppIsUpToDate() {
        val connection = Response(feedUrl, status = 404)
        val feed = PreviewUpdateFeed { url ->
            assertEquals(feedUrl, url.toString())
            connection
        }

        val failure = assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.check(15, 35) } }
        assertTrue(failure.message.orEmpty().contains("feed is unavailable"))
        assertTrue(connection.disconnected)
    }

    @Test fun onlyNewerCompatibleUpdatesAreOffered() = runBlocking {
        val feed = PreviewUpdateFeed { Response(feedUrl, bytes = manifest()) }

        assertEquals(PreviewUpdateCheck.Available(update()), feed.check(installedVersionCode = 15, sdkInt = 35))
        assertEquals(PreviewUpdateCheck.UpToDate, feed.check(installedVersionCode = 16, sdkInt = 35))
        assertEquals(PreviewUpdateCheck.UpToDate, feed.check(installedVersionCode = 17, sdkInt = 35))
        assertEquals(PreviewUpdateCheck.Incompatible("0.6.4", 29), feed.check(installedVersionCode = 15, sdkInt = 28))
    }

    @Test fun malformedOrOversizedFeedCannotOfferAnUpdate() {
        val invalid = listOf(
            """{"versionName":"\uZZZZ"}""".toByteArray(),
            ByteArray(24 * 1024 + 1),
            manifest().dropLast(1).toByteArray(),
            manifest() + " {}".toByteArray(),
            "{\"versionCode\":1,".toByteArray() + manifest().drop(1).toByteArray(),
            manifest { put("versionCode", "16") },
            manifest { put("versionCode", 0) },
            manifest { put("size", 256 * 1024 * 1024 + 1) },
            manifest { put("sha256", "invalid") },
            manifest { put("url", apkUrl.replace("/prabeshbhetwal/snaptok/", "/other/repository/")) },
            manifest { put("url", apkUrl.replace("https:", "http:")) },
            manifest { put("url", apkUrl.replace("github.com/", "github.com@outside.invalid/")) },
            manifest { put("url", "$apkUrl?unexpected=query") },
        )

        invalid.forEach { bytes ->
            val feed = PreviewUpdateFeed { Response(feedUrl, bytes = bytes) }
            assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.check(15, 35) } }
        }
    }

    @Test fun completeJsonInATruncatedResponseCannotOfferAnUpdate() {
        val bytes = manifest()
        val feed = PreviewUpdateFeed { Response(feedUrl, bytes = bytes, declaredLength = bytes.size + 1L) }
        assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.check(15, 35) } }
    }

    @Test fun verifiedDownloadFollowsOnlyTheReleaseCdnAndReportsBytes() = runBlocking {
        val manifest = Response(feedUrl, bytes = manifest())
        val redirect = Response(apkUrl, status = 302, location = cdnUrl)
        val response = Response(cdnUrl, bytes = apk, declaredLength = apk.size.toLong())
        val connections = ArrayDeque(listOf(manifest, redirect, response))
        val feed = PreviewUpdateFeed { url -> connections.removeFirst().also { assertEquals(it.url.toString(), url.toString()) } }
        val destination = folder.newFile("preview.apk")
        val progress = mutableListOf<Long>()

        feed.download((feed.check(15, 35) as PreviewUpdateCheck.Available).update, destination) { progress += it }

        assertArrayEquals(apk, destination.readBytes())
        assertEquals(listOf(apk.size.toLong()), progress)
        assertTrue(connections.isEmpty())
        assertTrue(listOf(manifest, redirect, response).all { it.disconnected && !it.instanceFollowRedirects })
    }

    @Test fun unknownOrWrongRepositoryRedirectNeverOpensAndDeletesStaging() {
        val redirects = listOf(
            cdnUrl.replace("1399107380", "1399107381"),
            cdnUrl.replace("release-assets.githubusercontent.com", "outside.invalid"),
            cdnUrl.replace("https:", "http:"),
            "$cdnUrl#unexpected",
        )

        redirects.forEachIndexed { index, location ->
            val redirect = Response(apkUrl, status = 302, location = location)
            val feed = PreviewUpdateFeed { url ->
                assertEquals(apkUrl, url.toString())
                redirect
            }
            val destination = folder.newFile("preview-$index.apk")

            assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.download(update(), destination) } }
            assertFalse(destination.exists())
            assertTrue(redirect.disconnected)
        }
    }

    @Test fun releaseRedirectLoopIsBounded() {
        var requests = 0
        val feed = PreviewUpdateFeed { url ->
            requests++
            Response(url.toString(), status = 302, location = cdnUrl)
        }
        val destination = folder.newFile("loop.apk")

        assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.download(update(), destination) } }
        assertEquals(3, requests)
        assertFalse(destination.exists())
    }

    @Test fun sizeOrHashMismatchDeletesStaging() {
        val cases = listOf(
            Response(apkUrl, bytes = apk.copyOf(3)),
            Response(apkUrl, bytes = apk.copyOf(5)),
            Response(apkUrl, bytes = apk.copyOf(4).also { it[0] = 0 }),
            Response(apkUrl, bytes = apk, declaredLength = 5),
        )

        cases.forEachIndexed { index, response ->
            val feed = PreviewUpdateFeed { response }
            val destination = folder.newFile("invalid-$index.apk")

            assertThrows(PreviewUpdateException::class.java) { runBlocking { feed.download(update(), destination) } }
            assertFalse(destination.exists())
            assertTrue(response.disconnected)
        }
    }

    @Test fun cancellationRemovesPartialApkAndClosesTheConnection() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val input = object : InputStream() {
            private var partial = false
            override fun read(): Int = error("Expected a buffered read")
            override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                if (!partial) {
                    bytes[offset] = apk[0]
                    partial = true
                    return 1
                }
                reading.complete(Unit)
                release.await()
                return -1
            }
        }
        val response = Response(apkUrl, body = input)
        val feed = PreviewUpdateFeed { response }
        val destination = folder.newFile("partial.apk")
        val transfer = launch { feed.download(update(), destination) }

        try {
            withTimeout(5_000) {
                reading.await()
                assertEquals(1L, destination.length())
                transfer.cancelAndJoin()
            }
        } finally {
            release.countDown()
        }
        assertFalse(destination.exists())
        assertTrue(response.disconnected)
    }

    @Test fun verifiesManifestEcdsaSignatureWhenPublicKeyIsConfigured() {
        runBlocking {
            val keyPairGen = java.security.KeyPairGenerator.getInstance("EC").apply {
                initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
            }
            val pair = keyPairGen.generateKeyPair()
            val pubBase64 = java.util.Base64.getEncoder().encodeToString(pair.public.encoded)
            val u = update()
            val signer = java.security.Signature.getInstance("SHA256withECDSA").apply {
                initSign(pair.private)
                update(PreviewUpdateFeed.canonicalManifestPayload(u.versionCode, u.versionName, u.minSdk.toLong(), u.size, u.sha256, u.url, u.releaseNotes))
            }
            val sigBase64 = java.util.Base64.getEncoder().encodeToString(signer.sign())

            val validFeed = PreviewUpdateFeed({ Response(feedUrl, bytes = manifest { put("signature", sigBase64) }) }, pubBase64)
            val verified = (validFeed.check(15, 35) as PreviewUpdateCheck.Available).update
            assertTrue(verified.signatureVerified)

            val missingSigFeed = PreviewUpdateFeed({ Response(feedUrl, bytes = manifest()) }, pubBase64)
            assertThrows(PreviewUpdateException::class.java) { runBlocking { missingSigFeed.check(15, 35) } }

            val tamperedFeed = PreviewUpdateFeed({ Response(feedUrl, bytes = manifest { put("signature", sigBase64); put("releaseNotes", "Tampered") }) }, pubBase64)
            assertThrows(PreviewUpdateException::class.java) { runBlocking { tamperedFeed.check(15, 35) } }
        }
    }

    private fun update() = PreviewUpdate(16, "0.6.4", 29, apk.size.toLong(), hash, apkUrl, "Download reliability improvements")

    private fun manifest(changes: JSONObject.() -> Unit = {}) = JSONObject().apply {
        val update = update()
        put("versionCode", update.versionCode)
        put("versionName", update.versionName)
        put("minSdk", update.minSdk)
        put("size", update.size)
        put("sha256", update.sha256)
        put("url", update.url)
        put("releaseNotes", update.releaseNotes)
        changes()
    }.toString().toByteArray(Charsets.UTF_8)

    private class Response(
        url: String,
        private val status: Int = 200,
        bytes: ByteArray = byteArrayOf(),
        private val declaredLength: Long = -1,
        private val location: String? = null,
        private val body: InputStream = ByteArrayInputStream(bytes),
    ) : HttpURLConnection(URL(url)) {
        var disconnected = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = declaredLength
        override fun getInputStream() = body
        override fun getHeaderField(name: String?) = location.takeIf { name == "Location" }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { disconnected = true }
    }
}
