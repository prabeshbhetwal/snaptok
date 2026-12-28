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
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Locale

internal class EngineUpdateException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Installs stable yt-dlp releases after verifying the publisher's signature and the archive. */
internal class EngineRelease(
    private val signature: EngineSignature,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    private data class ReleaseOffer(
        val version: String,
        val assetUrl: URI,
        val expectedSize: Long?,
    )

    fun update(target: File, smokeTest: (File) -> String): String {
        val installed = BundledExtractor.readVersion(target) ?: BundledExtractor.VERSION
        val offer = resolveLatestOffer(installed) ?: return installed
        val checksum = fetchVerifiedChecksum(offer.version)
        val staged = File.createTempFile("yt-dlp-update-", ".zip", requireNotNull(target.parentFile))
        try {
            downloadArchive(offer, staged)
            if (BundledExtractor.digest(staged) != checksum) {
                throw EngineUpdateException("The download engine did not match the signed checksum.")
            }
            if (BundledExtractor.readVersion(staged) != offer.version) {
                throw EngineUpdateException("The download engine version did not match the release.")
            }
            val reportedVersion = try {
                smokeTest(staged).trim()
            } catch (error: IOException) {
                throw EngineUpdateException("The verified download engine could not start.", error)
            }
            if (reportedVersion != offer.version) {
                throw EngineUpdateException("The verified download engine reported the wrong version.")
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return offer.version
        } finally {
            staged.delete()
        }
    }

    private fun downloadArchive(offer: ReleaseOffer, staged: File) {
        val limit = offer.expectedSize ?: MAX_ENGINE_BYTES
        request(offer.assetUrl) { connection ->
            val count = staged.outputStream().buffered().use { output ->
                copyResponseBody(connection, output, limit)
            }
            if (offer.expectedSize != null && count != offer.expectedSize) {
                throw EngineUpdateException("The download engine archive was incomplete.")
            }
        }
    }

    private fun resolveLatestOffer(installed: String): ReleaseOffer? {
        val apiResult = fetchApiOffer(installed)
        if (apiResult != null) return apiResult.offer
        return resolveViaRedirect(installed)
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
            copyResponseBody(connection, output, MAX_METADATA_BYTES)
            JSONObject(output.toString("UTF-8"))
        } finally {
            connection.disconnect()
        }

        val version = release.getString("tag_name")
        if (!BundledExtractor.isVersion(version) || release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw IOException("The stable engine release metadata was invalid.")
        }
        if (!isUpdate(version, installed)) return ApiOutcome(null)

        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp")
        val files = release.getJSONArray("assets")
        val asset = (0 until files.length()).asSequence().mapNotNull(files::optJSONObject)
            .singleOrNull { it.optString("name") == "yt-dlp" }
            ?: throw IOException("The stable engine release is missing its zip.")
        val size = asset.optLong("size")
        if (asset.optString("browser_download_url") != url.toString() || size !in 1..MAX_ENGINE_BYTES) {
            throw IOException("The engine release asset could not be verified.")
        }
        return ApiOutcome(ReleaseOffer(version, url, size))
    }

    private fun resolveViaRedirect(installed: String): ReleaseOffer? {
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
        if (!isUpdate(version, installed)) return null
        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp")
        return ReleaseOffer(version, url, expectedSize = null)
    }

    private fun isUpdate(version: String, installed: String): Boolean {
        if (BundledExtractor.isNewerVersion(installed, version)) {
            throw EngineUpdateException("The offered download engine is older than the installed version.")
        }
        return BundledExtractor.isNewerVersion(version, installed)
    }

    private fun fetchVerifiedChecksum(version: String): String {
        val sumsUrl = "https://github.com/yt-dlp/yt-dlp/releases/download/$version/SHA2-256SUMS"
        val checksums = try {
            val sums = readAsset(sumsUrl, MAX_CHECKSUMS_BYTES)
            signature.verify(sums, readAsset("$sumsUrl.sig", MAX_SIGNATURE_BYTES))
            sums
        } catch (error: IOException) {
            throw EngineUpdateException(
                "Could not verify the download engine publisher’s signature. Check for a SnapTok app update.",
                error,
            )
        }
        return parseChecksumForAsset(checksums.toString(Charsets.UTF_8), "yt-dlp")
            ?: throw EngineUpdateException("The signed checksums did not identify the download engine.")
    }

    private fun readAsset(url: String, limit: Long): ByteArray = request(URI(url)) { connection ->
        val output = ByteArrayOutputStream()
        copyResponseBody(connection, output, limit)
        output.toByteArray()
    }

    private fun <T> request(initial: URI, read: (HttpURLConnection) -> T): T {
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
                if (status !in redirectStatuses) throw IOException("The engine release could not be downloaded.")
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

    private fun copyResponseBody(connection: HttpURLConnection, output: OutputStream, limit: Long): Long {
        val declaredSize = connection.getHeaderField("Content-Length")?.let {
            it.toLongOrNull()?.takeIf { size -> size in 1..limit }
                ?: throw EngineUpdateException("The download engine release has an invalid size.")
        }
        val count = connection.inputStream.use { copyBounded(it, output, limit) }
        if (count == 0L || (declaredSize != null && count != declaredSize)) {
            throw EngineUpdateException("The download engine release was incomplete.")
        }
        return count
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long): Long {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw EngineUpdateException("The download engine release exceeded its size limit.")
            output.write(buffer, 0, count)
        }
    }

    internal companion object {
        const val MAX_METADATA_BYTES = 512 * 1024L
        const val MAX_CHECKSUMS_BYTES = 64 * 1024L
        const val MAX_SIGNATURE_BYTES = 8 * 1024L
        const val MAX_ENGINE_BYTES = 16 * 1024 * 1024L
        val metadata = URI("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
        val latestTagRedirect = URI("https://github.com/yt-dlp/yt-dlp/releases/latest")
        val latestTagLocation = Regex("https://github\\.com/yt-dlp/yt-dlp/releases/tag/([0-9]{4}\\.[0-9]{2}\\.[0-9]{2}(?:\\.[0-9]{6})?)")
        val redirectStatuses = setOf(301, 302, 303, 307, 308)
        val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        val cdnPath = Regex("/github-production-release-asset(?:-[a-f0-9]{6})?/307260205/[a-fA-F0-9-]{36}")

        internal fun parseChecksumForAsset(sumsText: String, assetName: String): String? {
            val linePattern = Regex("^([A-Fa-f0-9]{64})\\s+\\*?(.+)$")
            return sumsText.lineSequence()
                .mapNotNull(linePattern::matchEntire)
                .filter { it.groupValues[2] == assetName }
                .singleOrNull()?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        }
    }
}
