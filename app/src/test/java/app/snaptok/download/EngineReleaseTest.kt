package app.snaptok.download

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EngineReleaseTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun downloadsOnlyAGitHubAssetThatMatchesItsDigestAndZipVersion() {
        val archive = zip(latest)
        val destination = directory.newFile()
        val requests = mutableListOf<String>()
        val engine = EngineRelease { url ->
            requests += url.toString()
            when (url.host) {
                "api.github.com" -> reply(url, 200, release(archive))
                "github.com" -> reply(url, 302, location = cdn)
                "release-assets.githubusercontent.com" -> reply(url, 200, archive.readBytes())
                else -> error("Unexpected host")
            }
        }
        assertEquals(latest, engine.downloadIfNewer(BundledExtractor.VERSION, destination))
        assertArrayEquals(archive.readBytes(), destination.readBytes())
        assertEquals(listOf(metadata, asset, cdn), requests)
        requests.clear()
        assertNull(engine.downloadIfNewer(latest, destination))
        assertEquals(listOf(metadata), requests)
    }

    @Test fun rejectsASizeMatchedArchiveWithTheWrongDigestAndAnUntrustedRedirect() {
        val archive = zip(latest)
        val destination = directory.newFile()
        val corrupted = archive.readBytes().also { it[0] = 0 }
        fun engine(location: String) = EngineRelease { url ->
            when (url.host) {
                "api.github.com" -> reply(url, 200, release(archive))
                "github.com" -> reply(url, 302, location = location)
                "release-assets.githubusercontent.com" -> reply(url, 200, corrupted)
                else -> error("An untrusted URL was opened")
            }
        }
        assertThrows(IOException::class.java) { engine(cdn).downloadIfNewer(BundledExtractor.VERSION, destination) }
        assertThrows(IOException::class.java) {
            engine("https://example.org/update.zip").downloadIfNewer(BundledExtractor.VERSION, destination)
        }
    }

    @Test fun fallsBackToTagRedirectAndOfficialChecksumsWhenGitHubApiIsRateLimited() {
        val archive = zip(latest)
        val destination = directory.newFile()
        val sumsText = "${BundledExtractor.digest(archive)}  yt-dlp\n"
        val sumsCdn = "https://release-assets.githubusercontent.com/github-production-release-asset/307260205/22222222-2222-3333-4444-555555555555"
        val engine = EngineRelease { url ->
            when (url.toString()) {
                metadata -> reply(url, 403)
                "https://github.com/yt-dlp/yt-dlp/releases/latest" ->
                    reply(url, 302, location = "https://github.com/yt-dlp/yt-dlp/releases/tag/$latest")
                "https://github.com/yt-dlp/yt-dlp/releases/download/$latest/SHA2-256SUMS" ->
                    reply(url, 302, location = sumsCdn)
                sumsCdn -> reply(url, 200, sumsText.toByteArray())
                asset -> reply(url, 302, location = cdn)
                cdn -> reply(url, 200, archive.readBytes())
                else -> error("Unexpected URL: $url")
            }
        }
        assertEquals(latest, engine.downloadIfNewer(BundledExtractor.VERSION, destination))
        assertArrayEquals(archive.readBytes(), destination.readBytes())
    }

    private fun zip(version: String): File = directory.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("yt_dlp/version.py"))
            zip.write("__version__ = '$version'\n".toByteArray())
            zip.closeEntry()
        }
    }

    private fun release(archive: File): ByteArray = JSONObject()
        .put("tag_name", latest).put("draft", false).put("prerelease", false)
        .put("assets", JSONArray().put(JSONObject()
            .put("name", "yt-dlp").put("size", archive.length())
            .put("digest", "sha256:${BundledExtractor.digest(archive)}").put("browser_download_url", asset)))
        .toString().toByteArray()

    private fun reply(url: URL, status: Int, body: ByteArray = byteArrayOf(), location: String? = null) =
        object : HttpURLConnection(url) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getInputStream() = ByteArrayInputStream(body)
            override fun getHeaderField(name: String?) = if (name == "Location") location else null
        }

    private companion object {
        const val latest = "2026.12.05"
        const val metadata = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
        const val asset = "https://github.com/yt-dlp/yt-dlp/releases/download/$latest/yt-dlp"
        const val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/307260205/11111111-2222-3333-4444-555555555555"
    }
}
