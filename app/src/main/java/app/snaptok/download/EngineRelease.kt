package app.snaptok.download

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Fetches the stable zip and its SHA-256 from the official release, without executing it. */
internal class EngineRelease(private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) {
    fun downloadIfNewer(installed: String, destination: File): String? {
        val release = request(metadata, redirects = false) { connection ->
            val output = ByteArrayOutputStream()
            connection.inputStream.use { copyBounded(it, output, MAX_METADATA_BYTES) }
            JSONObject(output.toString("UTF-8"))
        }
        val version = release.getString("tag_name")
        if (!BundledExtractor.isVersion(version) || release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw IOException("The stable engine release metadata was invalid.")
        }
        if (version <= installed) return null

        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp")
        val files = release.getJSONArray("assets")
        val asset = (0 until files.length()).asSequence().mapNotNull(files::optJSONObject)
            .singleOrNull { it.optString("name") == "yt-dlp" }
            ?: throw IOException("The stable engine release is missing its zip.")
        val size = asset.optLong("size")
        val digest = asset.optString("digest").removePrefix("sha256:")
        if (asset.optString("browser_download_url") != url.toString() ||
            size !in 1..MAX_ENGINE_BYTES || !sha256.matches(digest) || asset.optString("digest") != "sha256:$digest") {
            throw IOException("The engine release asset could not be verified.")
        }
        request(url, redirects = true) { connection ->
            val count = connection.inputStream.use { input ->
                destination.outputStream().buffered().use { output -> copyBounded(input, output, size) }
            }
            if (count != size) throw IOException("The engine archive size did not match.")
        }
        if (BundledExtractor.digest(destination) != digest || BundledExtractor.readVersion(destination) != version) {
            throw IOException("The engine archive failed its integrity check.")
        }
        return version
    }

    private fun <T> request(initial: URI, redirects: Boolean, read: (HttpURLConnection) -> T): T {
        var address = initial
        repeat(3) {
            val connection = connect(address.toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "SnapTok-Android")
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                if (status == 200) return read(connection)
                if (!redirects || status !in redirectStatuses) throw IOException("The engine release could not be downloaded.")
                val remote = runCatching { URI(connection.getHeaderField("Location")) }.getOrNull()
                if (remote == null || remote.scheme != "https" || remote.host !in cdnHosts ||
                    !cdnPath.matches(remote.rawPath.orEmpty()) || remote.port != -1 ||
                    remote.rawUserInfo != null || remote.rawFragment != null) {
                    throw IOException("The engine release used an unexpected redirect.")
                }
                address = remote
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("The engine release returned too many redirects.")
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("The engine release exceeded its expected size.")
            output.write(buffer, 0, count)
        }
    }

    private companion object {
        const val MAX_METADATA_BYTES = 512 * 1024L
        const val MAX_ENGINE_BYTES = 16 * 1024 * 1024L
        val metadata = URI("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
        val sha256 = Regex("[a-f0-9]{64}")
        val redirectStatuses = setOf(301, 302, 303, 307, 308)
        val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        val cdnPath = Regex("/github-production-release-asset(?:-[a-f0-9]{6})?/307260205/[a-fA-F0-9-]{36}")
    }
}
