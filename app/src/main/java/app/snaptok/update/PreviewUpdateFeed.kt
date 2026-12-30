package app.snaptok.update

import android.util.JsonReader
import android.util.JsonToken
import app.snaptok.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

@ConsistentCopyVisibility
data class PreviewUpdate internal constructor(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val size: Long,
    val sha256: String,
    val url: String,
    val releaseNotes: String,
    val signatureVerified: Boolean = false,
)

class PreviewUpdateException(message: String) : IOException(message)

sealed interface PreviewUpdateCheck {
    data object UpToDate : PreviewUpdateCheck
    data class Incompatible(val versionName: String, val minSdk: Int) : PreviewUpdateCheck
    data class Available(val update: PreviewUpdate) : PreviewUpdateCheck
}

class PreviewUpdateFeed internal constructor(
    private val openConnection: (URL) -> HttpURLConnection,
    private val manifestPublicKeySpkiBase64: String?,
) {
    constructor() : this({ it.openConnection() as HttpURLConnection }, BuildConfig.PREVIEW_FEED_PUBLIC_KEY.ifBlank { null })

    internal constructor(openConnection: (URL) -> HttpURLConnection) : this(openConnection, null)

    suspend fun check(installedVersionCode: Long, sdkInt: Int): PreviewUpdateCheck = request(
        timeoutMs = 30_000,
        ioError = "Could not check for app updates. Check your connection and try again.",
    ) {
        fetch(feedUrl, allowAssetRedirects = false) { connection, status ->
            if (status != HttpURLConnection.HTTP_OK) {
                throw PreviewUpdateException("Could not verify whether an app update is available. The update feed is unavailable. Try again later.")
            }
            val update = readManifest(connection)
            when {
                update.versionCode <= installedVersionCode -> PreviewUpdateCheck.UpToDate
                update.minSdk > sdkInt -> PreviewUpdateCheck.Incompatible(update.versionName, update.minSdk)
                else -> PreviewUpdateCheck.Available(update)
            }
        }
    }

    /** Use a dedicated app-private file. A failed or cancelled transfer removes the destination. */
    suspend fun download(update: PreviewUpdate, destination: File, progress: (Long) -> Unit = {}) {
        var verified = false
        try {
            request(
                timeoutMs = 10 * 60_000,
                ioError = "Could not save the app update. Check your connection and free storage, then try again.",
            ) {
                val url = assetUrl(update.url) ?: throw PreviewUpdateException(INVALID_MANIFEST)
                if (update.size !in 1..MAX_APK_BYTES || !sha256.matches(update.sha256)) {
                    throw PreviewUpdateException(INVALID_MANIFEST)
                }
                fetch(url, allowAssetRedirects = true) { connection, status ->
                    if (status != HttpURLConnection.HTTP_OK) {
                        throw PreviewUpdateException("The app update is temporarily unavailable. Check for updates again later.")
                    }
                    writeVerifiedApk(connection, update, destination, progress)
                }
            }
            currentCoroutineContext().ensureActive()
            verified = true
        } finally {
            if (!verified) withContext(NonCancellable + Dispatchers.IO) { destination.delete() }
        }
    }

    private fun readManifest(connection: HttpURLConnection): PreviewUpdate {
        val declaredSize = connection.contentLengthLong
        if (declaredSize > MAX_MANIFEST_BYTES) throw PreviewUpdateException(INVALID_MANIFEST)
        val bytes = ByteArrayOutputStream()
        val received = connection.inputStream.use { input ->
            input.readChunks(MAX_MANIFEST_BYTES, INVALID_MANIFEST) { buffer, count, _ -> bytes.write(buffer, 0, count) }
        }
        if (declaredSize >= 0 && declaredSize != received) throw PreviewUpdateException(INVALID_MANIFEST)
        val manifest = try {
            readManifestFields(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
        } catch (_: IOException) {
            throw PreviewUpdateException(INVALID_MANIFEST)
        } catch (_: NumberFormatException) {
            throw PreviewUpdateException(INVALID_MANIFEST)
        } catch (_: IllegalStateException) {
            throw PreviewUpdateException(INVALID_MANIFEST)
        }
        val code = manifest["versionCode"]?.toLongOrNull() ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val name = manifest["versionName"] ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val minSdk = manifest["minSdk"]?.toLongOrNull() ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val size = manifest["size"]?.toLongOrNull() ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val digest = manifest["sha256"] ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val url = manifest["url"] ?: throw PreviewUpdateException(INVALID_MANIFEST)
        val notes = manifest["releaseNotes"] ?: throw PreviewUpdateException(INVALID_MANIFEST)
        if (code !in 1..Int.MAX_VALUE.toLong() || !versionName.matches(name) ||
            minSdk !in 1..Int.MAX_VALUE.toLong() || size !in 1..MAX_APK_BYTES ||
            !sha256.matches(digest) || assetUrl(url) == null || notes.length > 8_000 ||
            notes.any { it.isISOControl() && it !in "\n\r\t" }
        ) {
            throw PreviewUpdateException(INVALID_MANIFEST)
        }
        val normalizedDigest = digest.lowercase()
        val signatureVerified = verifyManifestSignature(
            code = code,
            name = name,
            minSdk = minSdk,
            size = size,
            sha256Hex = normalizedDigest,
            url = url,
            notes = notes,
            signatureBase64 = manifest["signature"],
        )
        return PreviewUpdate(code, name, minSdk.toInt(), size, normalizedDigest, url, notes, signatureVerified)
    }

    private fun readManifestFields(text: String): Map<String, String> = JsonReader(StringReader(text)).use { reader ->
        val seen = mutableSetOf<String>()
        val fields = mutableMapOf<String, String>()
        if (reader.peek() != JsonToken.BEGIN_OBJECT) throw PreviewUpdateException(INVALID_MANIFEST)
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (!seen.add(name)) throw PreviewUpdateException(INVALID_MANIFEST)
            val type = when (name) {
                "versionCode", "minSdk", "size" -> JsonToken.NUMBER
                "versionName", "sha256", "url", "releaseNotes", "signature" -> JsonToken.STRING
                else -> null
            }
            when {
                type == null || (name == "signature" && reader.peek() == JsonToken.NULL) -> reader.skipValue()
                reader.peek() == type -> fields[name] = reader.nextString()
                else -> throw PreviewUpdateException(INVALID_MANIFEST)
            }
        }
        reader.endObject()
        if (reader.peek() != JsonToken.END_DOCUMENT) throw PreviewUpdateException(INVALID_MANIFEST)
        fields
    }

    private fun verifyManifestSignature(
        code: Long,
        name: String,
        minSdk: Long,
        size: Long,
        sha256Hex: String,
        url: String,
        notes: String,
        signatureBase64: String?,
    ): Boolean {
        val publicKeyEncoded = manifestPublicKeySpkiBase64?.takeIf { it.isNotBlank() } ?: return false
        if (signatureBase64.isNullOrBlank()) {
            throw PreviewUpdateException("The app update manifest is missing a required cryptographic signature.")
        }
        val valid = runCatching {
            val keyBytes = Base64.getDecoder().decode(publicKeyEncoded)
            val sigBytes = Base64.getDecoder().decode(signatureBase64)
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(canonicalManifestPayload(code, name, minSdk, size, sha256Hex, url, notes))
            verifier.verify(sigBytes)
        }.getOrDefault(false)
        if (!valid) {
            throw PreviewUpdateException("The app update manifest signature could not be verified.")
        }
        return true
    }

    private fun writeVerifiedApk(
        connection: HttpURLConnection,
        update: PreviewUpdate,
        destination: File,
        progress: (Long) -> Unit,
    ) {
        val advertisedSize = connection.contentLengthLong
        if (advertisedSize >= 0 && advertisedSize != update.size) throw PreviewUpdateException(INVALID_SIZE)
        val digest = MessageDigest.getInstance("SHA-256")
        val progressInterval = maxOf(512 * 1024L, update.size / 100)
        var lastProgress = 0L
        val received = connection.inputStream.use { input ->
            destination.outputStream().use { output ->
                input.readChunks(update.size, INVALID_SIZE) { buffer, count, total ->
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    if (total < update.size && total - lastProgress >= progressInterval) {
                        lastProgress = total
                        progress(total)
                    }
                }
            }
        }
        if (received != update.size) throw PreviewUpdateException(INVALID_SIZE)
        val publishedDigest = update.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(digest.digest(), publishedDigest)) {
            throw PreviewUpdateException("The app update failed its integrity check. Check for updates again.")
        }
        progress(received)
    }

    private fun <T> fetch(
        initialUrl: URI,
        allowAssetRedirects: Boolean,
        read: (HttpURLConnection, Int) -> T,
    ): T {
        var url = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            val connection = openConnection(url.toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                if (status !in redirectStatuses) return read(connection, status)
                if (!allowAssetRedirects || hop == MAX_REDIRECTS) throw PreviewUpdateException(INVALID_REDIRECT)
                url = cdnUrl(connection.getHeaderField("Location")) ?: throw PreviewUpdateException(INVALID_REDIRECT)
            } finally {
                connection.disconnect()
            }
        }
        throw PreviewUpdateException(INVALID_REDIRECT)
    }

    private suspend fun <T> request(timeoutMs: Long, ioError: String, block: () -> T): T = try {
        withTimeout(timeoutMs) { runInterruptible(Dispatchers.IO, block) }
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw PreviewUpdateException("The app update request timed out. Try again.")
    } catch (error: PreviewUpdateException) {
        currentCoroutineContext().ensureActive()
        throw error
    } catch (_: SocketTimeoutException) {
        currentCoroutineContext().ensureActive()
        throw PreviewUpdateException("The app update request timed out. Try again.")
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        throw PreviewUpdateException(ioError)
    }

    internal companion object {
        const val MAX_MANIFEST_BYTES = 24 * 1024L
        const val MAX_APK_BYTES = 256 * 1024 * 1024L
        const val MAX_REDIRECTS = 2
        const val INVALID_MANIFEST = "The app update information could not be verified. Try again later."
        const val INVALID_REDIRECT = "The app update download redirected to an unexpected address."
        const val INVALID_SIZE = "The app update did not match its published file size. Try again."

        val feedUrl = URI("https://raw.githubusercontent.com/prabeshbhetwal/snaptok/master/updates/preview.json")
        val versionName = Regex("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}")
        val sha256 = Regex("[A-Fa-f0-9]{64}")
        val redirectStatuses = setOf(301, 302, 303, 307, 308)

        internal fun canonicalManifestPayload(
            code: Long,
            name: String,
            minSdk: Long,
            size: Long,
            sha256Hex: String,
            url: String,
            notes: String,
        ): ByteArray = "$code\n$name\n$minSdk\n$size\n${sha256Hex.lowercase()}\n$url\n$notes".toByteArray(Charsets.UTF_8)
        val assetPath = Regex("/prabeshbhetwal/snaptok/releases/download/[A-Za-z0-9][A-Za-z0-9._-]{0,127}/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.apk")
        val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
        // GitHub's release asset CDN paths include the numeric repository ID.
        val cdnPath = Regex("/github-production-release-asset(?:-[a-f0-9]{6})?/1399107380/[A-Fa-f0-9]{8}(?:-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}")

        fun assetUrl(raw: String): URI? = httpsUri(raw)?.takeIf {
            it.host == "github.com" && it.rawQuery == null && assetPath.matches(it.rawPath)
        }

        fun cdnUrl(raw: String?): URI? = httpsUri(raw)?.takeIf { it.host in cdnHosts && cdnPath.matches(it.rawPath) }

        fun httpsUri(raw: String?): URI? {
            if (raw == null || raw.length > 8_192) return null
            val uri = try { URI(raw) } catch (_: URISyntaxException) { return null }
            return uri.takeIf { it.scheme == "https" && it.host != null && it.port == -1 && it.rawUserInfo == null && it.rawFragment == null }
        }

        private inline fun InputStream.readChunks(
            limit: Long,
            limitMessage: String,
            consume: (ByteArray, Int, Long) -> Unit,
        ): Long {
            val buffer = ByteArray(64 * 1024)
            var received = 0L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = read(buffer, 0, minOf(buffer.size.toLong(), limit - received + 1).toInt())
                if (count < 0) return received
                received += count
                if (received > limit) throw PreviewUpdateException(limitMessage)
                consume(buffer, count, received)
            }
        }
    }
}
