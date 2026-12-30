package app.snaptok.download

import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPKeyPair
import org.bouncycastle.util.encoders.Hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A made-up yt-dlp release, signed with a test key and served without a network. JVM and device tests share it. */
abstract class FakeEngineRelease {
    internal val requests = mutableListOf<String>()

    internal fun offer(
        archive: File,
        tag: String = latest,
        checksums: ByteArray = checksum(archive),
        signedSums: ByteArray? = sign(checksums),
        candidate: ByteArray = archive.readBytes(),
        assetLocation: String = cdn,
        rateLimited: Boolean = false,
        fingerprint: String = Hex.toHexString(trustedKey.publicKey.fingerprint),
        replyOverride: (URL) -> HttpURLConnection? = { null },
    ): EngineRelease {
        val releaseRoot = "https://github.com/yt-dlp/yt-dlp/releases/download/$tag"
        return EngineRelease(EngineSignature(trustedKey.publicKey.encoded, fingerprint)) { url ->
            val address = url.toString()
            requests += address
            replyOverride(url) ?: when (address) {
                metadata -> if (rateLimited) reply(url, 403) else reply(url, 200, release(archive.length(), tag))
                latestRedirect -> reply(url, 302, location = "https://github.com/yt-dlp/yt-dlp/releases/tag/$tag")
                "$releaseRoot/SHA2-256SUMS" -> reply(url, 302, location = sumsCdn)
                "$releaseRoot/SHA2-256SUMS.sig" -> if (signedSums != null) reply(url, 200, signedSums) else reply(url, 404)
                "$releaseRoot/yt-dlp" -> reply(url, 302, location = assetLocation)
                sumsCdn -> reply(url, 200, checksums)
                cdn -> reply(url, 200, candidate)
                else -> error("Unexpected URL: $url")
            }
        }
    }

    internal fun checksum(file: File): ByteArray = "${BundledExtractor.digest(file)}  yt-dlp\n".toByteArray()

    /** [launcher] goes before the zip data, as in an official release file. */
    internal fun writeEngineArchive(
        file: File,
        version: String,
        channel: String = "stable",
        origin: String = "yt-dlp/yt-dlp",
        launcher: String = "",
    ) = file.outputStream().use { output ->
        output.write(launcher.toByteArray())
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("yt_dlp/__init__.py"))
            zip.write("# Another file comes first\n".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("yt_dlp/version.py"))
            zip.write("__version__ = '$version'\nCHANNEL = '$channel'\nORIGIN = '$origin'\n".toByteArray())
            zip.closeEntry()
        }
    }

    private fun release(size: Long, tag: String): ByteArray = JSONObject()
        .put("tag_name", tag).put("draft", false).put("prerelease", false)
        .put("assets", JSONArray().put(JSONObject()
            .put("name", "yt-dlp").put("size", size)
            .put("digest", "sha256:${"0".repeat(64)}")
            .put("browser_download_url", "https://github.com/yt-dlp/yt-dlp/releases/download/$tag/yt-dlp")))
        .toString().toByteArray()

    internal fun reply(
        url: URL,
        status: Int,
        body: ByteArray = byteArrayOf(),
        location: String? = null,
        readFailure: IOException? = null,
    ): HttpURLConnection =
        object : HttpURLConnection(url) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getInputStream() = if (readFailure != null) throw readFailure else ByteArrayInputStream(body)
            override fun getHeaderField(name: String?) = if (name == "Location") location else null
        }

    internal companion object {
        /** The first 23 bytes of every official release file. */
        const val LAUNCHER = "#!/usr/bin/env python3\n"
        val trustedKey by lazy { testKey() }
        val otherKey by lazy { testKey() }

        private fun testKey(): JcaPGPKeyPair {
            val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            return JcaPGPKeyPair(4, PublicKeyAlgorithmTags.RSA_GENERAL, generator.generateKeyPair(), Date(0))
        }

        fun sign(
            sums: ByteArray,
            key: JcaPGPKeyPair = trustedKey,
            hash: Int = HashAlgorithmTags.SHA512,
            type: Int = PGPSignature.BINARY_DOCUMENT,
        ): ByteArray {
            val signer = BcPGPContentSignerBuilder(key.publicKey.algorithm, hash)
            return PGPSignatureGenerator(signer, key.publicKey).apply {
                init(type, key.privateKey)
                update(sums)
            }.generate().encoded
        }

        const val latest = "2027.01.05"
        const val metadata = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
        const val latestRedirect = "https://github.com/yt-dlp/yt-dlp/releases/latest"
        const val asset = "https://github.com/yt-dlp/yt-dlp/releases/download/$latest/yt-dlp"
        const val sums = "https://github.com/yt-dlp/yt-dlp/releases/download/$latest/SHA2-256SUMS"
        const val signature = "$sums.sig"
        const val sumsCdn = "https://release-assets.githubusercontent.com/github-production-release-asset/307260205/22222222-2222-3333-4444-555555555555"
        const val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/307260205/11111111-2222-3333-4444-555555555555"
    }
}
