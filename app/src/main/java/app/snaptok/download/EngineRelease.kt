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
import java.util.Locale

/**
 * Fetches the stable yt-dlp zip and verifies its SHA-256 against the official GitHub release
 * (falling back from the rate-limited REST API to GitHub's tag redirect + SHA2-256SUMS).
 */
internal class EngineRelease(private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) {
    private data class ReleaseOffer(
        val version: String,
        val assetUrl: URI,
        val expectedSize: Long?,
        val expectedSha256: String,
    )

    fun downloadIfNewer(installed: String, destination: File): String? {
        val offer = resolveLatestOffer(installed) ?: return null
        if (!BundledExtractor.isNewerVersion(offer.version, installed)) return null
        val maxBytes = offer.expectedSize ?: MAX_ENGINE_BYTES
        request(offer.assetUrl, redirects = true) { connection ->
            val count = connection.inputStream.use { input ->
                destination.outputStream().buffered().use { output -> copyBounded(input, output, maxBytes) }
            }
            if (offer.expectedSize != null && count != offer.expectedSize) {
                throw IOException("The engine archive size did not match.")
            }
            if (count <= 0L) throw IOException("The engine archive was empty.")
        }
        val actualDigest = BundledExtractor.digest(destination)
        if (!actualDigest.equals(offer.expectedSha256, ignoreCase = true) ||
            BundledExtractor.readVersion(destination) != offer.version
        ) {
            throw IOException("The engine archive failed its integrity check.")
        }
        return offer.version
    }

    private fun resolveLatestOffer(installed: String): ReleaseOffer? {
        val apiResult = fetchApiOffer(installed)
        if (apiResult != null) return apiResult.offer
        return resolveViaRedirectAndChecksums(installed)
    }

    private data class ApiOutcome(val offer: ReleaseOffer?)

    private fun fetchApiOffer(installed: String): ApiOutcome? {
        val connection = connect(metadata.toURL())
        val release = try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "SnapTok-Android")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            if (status == 403 || status == 429) {
                // GitHub unauthenticated REST API (60 req/hr per IP) hit rate limit: fall back cleanly.
                return null
            }
            if (status != 200) throw IOException("The engine release could not be downloaded.")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { copyBounded(it, output, MAX_METADATA_BYTES) }
            JSONObject(output.toString("UTF-8"))
        } finally {
            connection.disconnect()
        }

        val version = release.getString("tag_name")
        if (!BundledExtractor.isVersion(version) || release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw IOException("The stable engine release metadata was invalid.")
        }
        if (!BundledExtractor.isNewerVersion(version, installed)) return ApiOutcome(null)

        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp")
        val files = release.getJSONArray("assets")
        val asset = (0 until files.length()).asSequence().mapNotNull(files::optJSONObject)
            .singleOrNull { it.optString("name") == "yt-dlp" }
            ?: throw IOException("The stable engine release is missing its zip.")
        val size = asset.optLong("size")
        if (asset.optString("browser_download_url") != url.toString() || size !in 1..MAX_ENGINE_BYTES) {
            throw IOException("The engine release asset could not be verified.")
        }
        val rawDigest = asset.optString("digest")
        val digest = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
            rawDigest.substringAfter(':').lowercase(Locale.ROOT)
        } else {
            // Fall back to official SHA2-256SUMS asset in the same release if GitHub API omits digest.
            fetchOfficialChecksum(version)
        }
        if (!sha256.matches(digest)) {
            throw IOException("The engine release asset could not be verified.")
        }
        return ApiOutcome(ReleaseOffer(version, url, size, digest))
    }

    private fun resolveViaRedirectAndChecksums(installed: String): ReleaseOffer? {
        val connection = connect(latestTagRedirect.toURL())
        val version = try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "SnapTok-Android")
            val status = connection.responseCode
            if (status !in redirectStatuses) throw IOException("The engine release could not be checked.")
            val location = connection.getHeaderField("Location").orEmpty()
            val match = latestTagLocation.matchEntire(location)
                ?: throw IOException("The engine release redirect was invalid.")
            match.groupValues[1]
        } finally {
            connection.disconnect()
        }
        if (!BundledExtractor.isVersion(version)) throw IOException("The stable engine release tag was invalid.")
        if (!BundledExtractor.isNewerVersion(version, installed)) return null
        val digest = fetchOfficialChecksum(version)
        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp")
        return ReleaseOffer(version, url, expectedSize = null, expectedSha256 = digest)
    }

    private fun fetchOfficialChecksum(version: String): String {
        val sumsUrl = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/SHA2-256SUMS")
        val text = request(sumsUrl, redirects = true) { connection ->
            val output = ByteArrayOutputStream()
            connection.inputStream.use { copyBounded(it, output, MAX_CHECKSUMS_BYTES) }
            output.toString("UTF-8")
        }
        return parseChecksumForAsset(text, "yt-dlp")
            ?: throw IOException("The official engine checksum could not be verified.")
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

    internal companion object {
        const val MAX_METADATA_BYTES = 512 * 1024L
        const val MAX_CHECKSUMS_BYTES = 64 * 1024L
        const val MAX_ENGINE_BYTES = 16 * 1024 * 1024L
        val metadata = URI("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
        val latestTagRedirect = URI("https://github.com/yt-dlp/yt-dlp/releases/latest")
        val latestTagLocation = Regex("https://github\\.com/yt-dlp/yt-dlp/releases/tag/([0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(?:\\.[0-9]{6})?)")
        val sha256 = Regex("[a-f0-9]{64}")
        val redirectStatuses = setOf(301, 302, 303, 307, 308)
        val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        val cdnPath = Regex("/github-production-release-asset(?:-[a-f0-9]{6})?/307260205/[a-fA-F0-9-]{36}")

        internal fun parseChecksumForAsset(sumsText: String, assetName: String): String? {
            val linePattern = Regex("^([A-Fa-f0-9]{64})\\s+\\*?(.+)$")
            for (line in sumsText.lineSequence()) {
                val match = linePattern.matchEntire(line.trim()) ?: continue
                if (match.groupValues[2].trim() == assetName) {
                    return match.groupValues[1].lowercase(Locale.ROOT)
                }
            }
            return null
        }
    }
}
